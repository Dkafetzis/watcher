package io.universe;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.universe.entities.ComicFile;
import io.universe.services.ConverterService;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import net.lingala.zip4j.ZipFile;
import net.lingala.zip4j.model.FileHeader;
import org.apache.commons.io.FileUtils;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Integration test for {@link ConverterService}: registered comics are repacked from CBR to
 * CBZ and their pages converted to WebP in place, with the database rows following the files.
 * The scheduled methods are invoked directly - the 10-minute cadence is far too slow to wait
 * on - and the scheduler stays off so nothing races the test for the fixtures.
 *
 * <p>Each test runs in its own transaction and asserts only against rows and files it created,
 * so the tests stay independent of execution order and of leftover state.
 */
@QuarkusTest
@TestProfile(ConverterIT.ItProfile.class)
class ConverterIT {

    /** Isolated base directory holding this run's work/library/watch folders. */
    private static final Path BASE_DIR = initBaseDir();

    /**
     * Shared through a system property so every classloader copy of this test agrees on the
     * same directories (same trick as {@link WatcherIT}).
     */
    private static final String BASE_DIR_PROPERTY = "watcher.converter-it.base-dir";

    @ConfigProperty(name = "work.directory")
    String workDirectory;

    @ConfigProperty(name = "library.directory")
    String libraryDirectory;

    @Inject
    ConverterService converterService;

    @Inject
    ComicFile.ComicFileRepo comicFiles;

    @AfterAll
    static void removeBaseDir() {
        FileUtils.deleteQuietly(BASE_DIR.toFile());
    }

    private static Path initBaseDir() {
        String shared = System.getProperty(BASE_DIR_PROPERTY);
        if (shared != null) {
            return Path.of(shared);
        }
        try {
            Path base = Files.createTempDirectory("watcher-converter-it");
            Files.createDirectories(base.resolve("work"));
            Files.createDirectories(base.resolve("library"));
            Files.createDirectories(base.resolve("watch"));
            System.setProperty(BASE_DIR_PROPERTY, base.toString());
            return base;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private Path copyFixture(String resourcePath, Path target) throws IOException {
        try (InputStream in = getClass().getResourceAsStream(resourcePath)) {
            assertNotNull(in, "missing test fixture: " + resourcePath);
            Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
        }
        return target;
    }

    private ComicFile register(String relativePath, ComicFile.FileType type) {
        ComicFile comic = new ComicFile();
        comic.path = relativePath;
        comic.fileType = type;
        comic.toWebP = true;
        comic.unsorted = true;
        comicFiles.persist(comic);
        return comic;
    }

    @Test
    @Transactional
    void cbrComicIsRepackedAsCbzAndItsPagesConvertedToWebP() throws Exception {
        Path unsorted = Path.of(libraryDirectory).resolve("unsorted");
        Files.createDirectories(unsorted);

        // Arrange: a CBR comic registered in the database, pages still in raster formats.
        Path cbr = copyFixture("/comics/comic-pages.cbr", unsorted.resolve("chain.cbr"));
        register("unsorted/chain.cbr", ComicFile.FileType.CBR);

        // Act 1: repack the CBR as a CBZ.
        converterService.convertToCBZ();

        // Assert: the original is consumed and replaced by a CBZ holding the raster pages.
        assertFalse(Files.exists(cbr), "the CBR should be consumed by the conversion");
        Path cbz = unsorted.resolve("chain.cbz");
        assertTrue(Files.isRegularFile(cbz), "expected a CBZ next to where the CBR was");
        assertEquals(Set.of("page-01.png", "page-02.png", "cover.jpg"), zipEntries(cbz),
                "the repacked CBZ should hold the original pages");
        ComicFile repacked = rowFor("unsorted/chain.cbz");
        assertEquals(ComicFile.FileType.CBZ, repacked.fileType,
                "the row should follow the file to its new type");
        assertTrue(Boolean.TRUE.equals(repacked.toWebP),
                "the repacked CBZ still needs its WebP conversion");
        assertFalse(Files.exists(Path.of(workDirectory).resolve("chain")),
                "extraction leftovers should be cleaned from the work directory");

        // Act 2: convert the pages of the CBZ to WebP.
        converterService.convertToWebP();

        // Assert: the same archive, now holding WebP pages, with the flag cleared.
        assertEquals(Set.of("page-01.webp", "page-02.webp", "cover.webp"), zipEntries(cbz),
                "every image page should be WebP after conversion");
        assertFalse(Boolean.TRUE.equals(rowFor("unsorted/chain.cbz").toWebP),
                "the conversion flag should be cleared");

        // Act 3 + Assert: a second pass is a no-op for already converted comics.
        byte[] converted = Files.readAllBytes(cbz);
        converterService.convertToWebP();
        assertArrayEquals(converted, Files.readAllBytes(cbz),
                "already converted comics must not be touched again");
    }

    @Test
    @Transactional
    void unsupportedConflictingAndMissingRowsAreSkipped() throws Exception {
        Path unsorted = Path.of(libraryDirectory).resolve("unsorted");
        Files.createDirectories(unsorted);

        // CB7 has no extractor yet: file and row must survive untouched.
        Path cb7 = unsorted.resolve("skipped.cb7");
        Files.write(cb7, "dummy 7z payload".getBytes(StandardCharsets.UTF_8));
        register("unsorted/skipped.cb7", ComicFile.FileType.CB7);

        // A CBR whose target CBZ name is taken: the existing archive must not be clobbered.
        Path existingCbz = copyFixture("/comics/sample-comic.cbz", unsorted.resolve("taken.cbz"));
        byte[] existingBytes = Files.readAllBytes(existingCbz);
        Path conflictingCbr = copyFixture("/comics/comic-pages.cbr", unsorted.resolve("taken.cbr"));
        register("unsorted/taken.cbr", ComicFile.FileType.CBR);

        // A row whose file vanished: the conversion must skip it gracefully.
        register("unsorted/ghost.cbr", ComicFile.FileType.CBR);

        // Act:
        converterService.convertToCBZ();

        // Assert: nothing was converted, renamed or removed.
        assertArrayEquals("dummy 7z payload".getBytes(StandardCharsets.UTF_8),
                Files.readAllBytes(cb7), "the CB7 should be left alone");
        assertArrayEquals(existingBytes, Files.readAllBytes(existingCbz),
                "an existing CBZ must never be overwritten by a conversion");
        assertTrue(Files.isRegularFile(conflictingCbr),
                "the conflicting CBR should be left alone");

        // Assert against this test's own rows only, so state from other tests cannot leak in.
        Map<String, ComicFile.FileType> expectedRows = Map.of(
                "unsorted/skipped.cb7", ComicFile.FileType.CB7,
                "unsorted/taken.cbr", ComicFile.FileType.CBR,
                "unsorted/ghost.cbr", ComicFile.FileType.CBR);
        for (Map.Entry<String, ComicFile.FileType> entry : expectedRows.entrySet()) {
            ComicFile row = rowFor(entry.getKey());
            assertEquals(entry.getValue(), row.fileType,
                    "the row for " + entry.getKey() + " should keep its file type");
        }
    }

    private ComicFile rowFor(String relativePath) {
        return comicFiles.listAll().stream()
                .filter(row -> relativePath.equals(row.path))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no database row for " + relativePath));
    }

    private static Set<String> zipEntries(Path archive) throws IOException {
        try (ZipFile zipped = new ZipFile(archive.toFile())) {
            return zipped.getFileHeaders().stream()
                    .map(FileHeader::getFileName)
                    .collect(Collectors.toSet());
        }
    }

    /**
     * Points the application at throwaway directories. The scheduler stays off - the test
     * drives the conversion methods directly - and the dev-services Postgres gets a dedicated
     * port so it neither collides with a developer instance nor with the other IT profiles.
     */
    public static class ItProfile implements QuarkusTestProfile {

        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of(
                    "work.directory", BASE_DIR.resolve("work").toString(),
                    "library.directory", BASE_DIR.resolve("library").toString(),
                    "watch.directory", BASE_DIR.resolve("watch").toString(),
                    "quarkus.http.port", "0",
                    "quarkus.scheduler.enabled", "false",
                    "quarkus.datasource.devservices.port", "55434",
                    "quarkus.hibernate-orm.schema-management.strategy", "drop-and-create");
        }
    }
}
