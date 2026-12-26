
package io.universe;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.universe.entities.ComicFile;
import io.universe.services.ConverterService;
import io.universe.services.WatchDirService;
import io.universe.utilities.conversion.Webp;
import io.universe.utilities.extraction.Rar;
import io.universe.utilities.extraction.Zip;
import jakarta.inject.Inject;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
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
 * Integration test for the watcher application. Boots the Quarkus application with isolated
 * work/library/watch directories, drops comic fixtures into the watch directory and exercises
 * the conversion pipeline that already exists ({@link Zip#unzipFile}, {@link Rar#extractRAR} +
 * {@link Webp#convertDir} + {@link Zip#zipDir}) against what the running application sees.
 *
 * <p>The watch-directory scanner itself is covered by {@link WatchDirImportIT}; the profile
 * used here keeps the scheduler off so these tests can drive the pipeline stages manually
 * without the scanner racing them for the fixtures.
 */
@QuarkusTest
@TestProfile(WatcherIT.ItProfile.class)
class WatcherIT {

    /** Isolated base directory holding this run's work/library/watch folders. */
    private static final Path BASE_DIR = initBaseDir();

    /**
     * The test class can be loaded by more than one classloader (Quarkus test harness), and
     * each copy would otherwise create its own temp directory. Sharing the path through a JVM
     * system property keeps the profile overrides and the test assertions in sync.
     */
    private static final String BASE_DIR_PROPERTY = "watcher.it.base-dir";

    @ConfigProperty(name = "work.directory")
    String workDirectory;

    @ConfigProperty(name = "library.directory")
    String libraryDirectory;

    @ConfigProperty(name = "watch.directory")
    String watchDirectory;

    @Inject
    WatchDirService watchDirService;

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
            Path base = Files.createTempDirectory("watcher-it");
            Files.createDirectories(base.resolve("work"));
            Files.createDirectories(base.resolve("library"));
            Files.createDirectories(base.resolve("watch"));
            System.setProperty(BASE_DIR_PROPERTY, base.toString());
            return base;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Copies a fixture from src/test/resources into the watch directory. */
    private Path copyFixture(String resourcePath, Path target) throws IOException {
        try (InputStream in = getClass().getResourceAsStream(resourcePath)) {
            assertNotNull(in, "missing test fixture: " + resourcePath);
            Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
        }
        return target;
    }

    @Test
    void applicationStartsWithIsolatedWorkLibraryWatchDirectories() {
        // Config injection only succeeds inside a running application context, so reaching
        // these assertions already proves the application started with our configuration.
        assertEquals(BASE_DIR.resolve("work").toString(), workDirectory);
        assertEquals(BASE_DIR.resolve("library").toString(), libraryDirectory);
        assertEquals(BASE_DIR.resolve("watch").toString(), watchDirectory);
        assertTrue(Files.isDirectory(Path.of(workDirectory)));
        assertTrue(Files.isDirectory(Path.of(libraryDirectory)));
        assertTrue(Files.isDirectory(Path.of(watchDirectory)));
    }

    @Test
    void comicsDroppedIntoWatchDirectoryAreConvertedToWebp() throws Exception {
        Path watch = Path.of(watchDirectory);
        Path work = Path.of(workDirectory);

        // Arrange: some test comic files land in the watch directory - one archive and two
        // loose image pages.
        Path archive = copyFixture("/comics/sample-comic.cbz", watch.resolve("sample-comic.cbz"));
        Path looseCover = copyFixture("/comics/cover.jpg", watch.resolve("cover.jpg"));
        Path loosePage = copyFixture("/comics/page-01.png", watch.resolve("page-01.png"));
        byte[] archiveBytes = Files.readAllBytes(archive);

        // Act: run the pipeline stages the application will eventually run on its own:
        // archives are unpacked into the work directory, images are converted in place.
        Zip.unzipFile(work.toString(), archive.toFile());
        Webp.convertDir(watch.toFile());
        Webp.convertDir(work.resolve("sample-comic").toFile());

        // Assert: every image page of the archive ended up as WebP in the work directory.
        Path extractedPages = work.resolve("sample-comic");
        for (String page : List.of("page-01", "page-02", "cover")) {
            assertTrue(
                    Files.isRegularFile(extractedPages.resolve(page + ".webp")),
                    "expected converted page in work directory: " + page);
        }

        // Loose images dropped next to the archive were converted in place, originals gone.
        assertTrue(Files.isRegularFile(watch.resolve("page-01.webp")));
        assertFalse(Files.exists(loosePage), "source png should be deleted after conversion");
        assertTrue(Files.isRegularFile(watch.resolve("cover.webp")));
        assertFalse(Files.exists(looseCover), "source jpg should be deleted after conversion");

        // The archive itself is not an image: it must survive the conversion untouched.
        assertTrue(Files.isRegularFile(archive));
        assertArrayEquals(archiveBytes, Files.readAllBytes(archive));
    }

    /**
     * CBR branch of the pipeline: a RAR comic dropped into the watch directory must be unpacked
     * into the work directory, its pages converted to WebP and re-packed as a CBZ in the library.
     *
     * <p>Fixture provenance: packed with rarlab's RAR 7.30 ({@code rar a comic-pages.cbr ...},
     * RAR 5 format) from this repo's own comic page fixtures (page-01.png, page-02.png,
     * cover.jpg — the same pages sample-comic.cbz contains). junrar decodes RAR but cannot
     * encode it, so the fixture is committed rather than built at test time.
     */
    @Test
    void cbrComicsAreUnpackedConvertedToWebpAndRepackedAsCbz() throws Exception {
        Path watch = Path.of(watchDirectory);
        Path work = Path.of(workDirectory);
        Path library = Path.of(libraryDirectory);
        List<String> archivePages = List.of("page-01.png", "page-02.png", "cover.jpg");

        // Arrange: a real .cbr comic lands in the watch directory.
        Path archive = copyFixture("/comics/comic-pages.cbr", watch.resolve("comic-pages.cbr"));
        byte[] archiveBytes = Files.readAllBytes(archive);

        // Act: the archive stages of the pipeline - unpack into work, convert the pages,
        // re-pack the converted directory as a .cbz in the library.
        Rar.extractRAR(work.toString(), archive.toFile());
        Path pages = work.resolve("comic-pages");
        for (String page : archivePages) {
            assertTrue(
                    Files.isRegularFile(pages.resolve(page)),
                    "expected extracted file " + page + " from the cbr");
        }
        Webp.convertDir(pages.toFile());
        Zip.zipDir(library.toString(), pages.toFile());

        // Assert: every page ended up as WebP inside a fresh .cbz in the library, and the
        // intermediate page directory was consumed by the re-pack.
        try (ZipFile cbz = new ZipFile(library.resolve("comic-pages.cbz").toFile())) {
            Set<String> entries =
                    cbz.getFileHeaders().stream()
                            .map(FileHeader::getFileName)
                            .collect(Collectors.toSet());
            assertEquals(
                    Set.of("page-01.webp", "page-02.webp", "cover.webp"),
                    entries,
                    "library cbz should contain exactly the converted pages");
        }
        assertFalse(Files.exists(pages), "converted page directory should be deleted after re-packing");

        // The original CBR is not an image: it must survive the pipeline untouched.
        assertTrue(Files.isRegularFile(archive));
        assertArrayEquals(archiveBytes, Files.readAllBytes(archive));
    }

    /**
     * End-to-end chain: a comic dropped into the watch directory is imported into the
     * library's unsorted folder, repacked from CBR to CBZ and its pages converted to WebP -
     * with the database row following the file through every stage. The scheduled methods are
     * invoked directly (this profile keeps the scheduler off) so the chain runs in order
     * without waiting on the cadences.
     */
    @Test
    void newComicIsImportedAndConvertedThroughTheFullPipeline() throws Exception {
        Path watch = Path.of(watchDirectory);
        Path unsorted = Path.of(libraryDirectory).resolve("unsorted");

        // Start from an empty watch directory: sibling tests leave fixtures behind.
        FileUtils.deleteQuietly(watch.toFile());
        Files.createDirectories(watch);

        // Arrange: a RAR comic lands in the watch directory.
        copyFixture("/comics/comic-pages.cbr", watch.resolve("chain-e2e.cbr"));

        // Act: import, repack as CBZ, convert the pages to WebP.
        watchDirService.addFromWatchDir();
        converterService.convertToCBZ();
        converterService.convertToWebP();

        // Assert: the comic sits in the unsorted library folder as a CBZ of WebP pages.
        Path cbz = unsorted.resolve("chain-e2e.cbz");
        assertTrue(Files.isRegularFile(cbz),
                "expected the converted comic in the unsorted library directory");
        try (ZipFile packed = new ZipFile(cbz.toFile())) {
            Set<String> entries = packed.getFileHeaders().stream()
                    .map(FileHeader::getFileName)
                    .collect(Collectors.toSet());
            assertEquals(Set.of("page-01.webp", "page-02.webp", "cover.webp"), entries,
                    "the converted comic should hold exactly the WebP pages");
        }
        assertFalse(Files.exists(watch.resolve("chain-e2e.cbr")),
                "the source CBR should have been consumed");

        // Assert: the database row followed the file through both conversions.
        ComicFile row = comicFiles.listAll().stream()
                .filter(comic -> "unsorted/chain-e2e.cbz".equals(comic.path))
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "no database row for the converted comic"));
        assertEquals(ComicFile.FileType.CBZ, row.fileType);
    }

    /**
     * Points the application at throwaway directories and keeps the test independent of the
     * environment: an ephemeral HTTP port (the fixed 8080 may be occupied), the scheduler
     * switched off (the manual pipeline tests below must not race the watch-directory
     * scanner for their fixtures) and a dedicated dev-services Postgres port (5234 belongs
     * to dev mode and may be taken by a running instance).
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
                    "quarkus.datasource.devservices.port", "55432",
                    "quarkus.hibernate-orm.schema-management.strategy", "drop-and-create");
        }
    }
}