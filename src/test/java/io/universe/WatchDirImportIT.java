package io.universe;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.universe.entities.ComicFile;
import io.universe.services.WatchDirService;
import jakarta.inject.Inject;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import org.apache.commons.io.FileUtils;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Integration test for the watch-directory import ({@link WatchDirService#addFromWatchDir()}):
 * comic archives dropped into the watch directory must end up in the library's {@code unsorted}
 * sub-directory and be registered in the database - with the path stored relative to the library
 * directory - while anything that is not a comic archive must be left alone.
 *
 * <p>The scheduled method is invoked directly and the scheduler stays off: the same application
 * instance also hosts {@link ConverterService}, whose passes would rename and re-pack the very
 * archives this test inspects, turning an autonomous run into a race.
 */
@QuarkusTest
@TestProfile(WatchDirImportIT.ItProfile.class)
class WatchDirImportIT {

    /** Isolated base directory holding this run's work/library/watch folders. */
    private static final Path BASE_DIR = initBaseDir();

    /**
     * Shared through a system property so every classloader copy of this test agrees on the
     * same directories (same trick as {@link WatcherIT}).
     */
    private static final String BASE_DIR_PROPERTY = "watcher.import-it.base-dir";

    /** Dropped comics: one of every supported type, extensions deliberately mixed case. */
    private static final Map<String, ComicFile.FileType> DROPPED_COMICS = Map.of(
            "import-me.cbz", ComicFile.FileType.CBZ,
            "IMPORT-ME.CBR", ComicFile.FileType.CBR,
            "seven-bit.cb7", ComicFile.FileType.CB7);

    /** Files that are not comic archives and must stay in the watch directory. */
    private static final List<String> IGNORED_FILES = List.of("notes.txt", "cover.jpg");

    @ConfigProperty(name = "library.directory")
    String libraryDirectory;

    @ConfigProperty(name = "watch.directory")
    String watchDirectory;

    @Inject
    WatchDirService watchDirService;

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
            Path base = Files.createTempDirectory("watcher-import-it");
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

    @Test
    void comicsDroppedIntoWatchDirectoryAreMovedToUnsortedAndRegistered() throws Exception {
        Path watch = Path.of(watchDirectory);
        Path unsorted = Path.of(libraryDirectory).resolve("unsorted");

        // Arrange: one archive of every supported type plus decoy files.
        copyFixture("/comics/sample-comic.cbz", watch.resolve("import-me.cbz"));
        copyFixture("/comics/comic-pages.cbr", watch.resolve("IMPORT-ME.CBR"));
        Files.write(watch.resolve("seven-bit.cb7"),
                "dummy 7z payload".getBytes(StandardCharsets.UTF_8));
        Files.writeString(watch.resolve("notes.txt"), "plain text, must be ignored");
        copyFixture("/comics/cover.jpg", watch.resolve("cover.jpg"));

        // Act: run the scheduled import once, synchronously.
        watchDirService.addFromWatchDir();

        // Assert: the comics left the watch directory and landed in the unsorted folder.
        for (String name : DROPPED_COMICS.keySet()) {
            assertFalse(Files.exists(watch.resolve(name)),
                    name + " should have been moved out of the watch directory");
            assertTrue(Files.isRegularFile(unsorted.resolve(name)),
                    name + " should have landed in the unsorted directory");
        }
        for (String name : IGNORED_FILES) {
            assertTrue(Files.isRegularFile(watch.resolve(name)),
                    name + " is not a comic archive and must be left alone");
        }

        // Assert: exactly the dropped comics are registered, with the right type and path.
        List<ComicFile> registered = comicFiles.listAll();
        assertEquals(DROPPED_COMICS.size(), registered.size(),
                "only the dropped comics should be registered");
        for (Map.Entry<String, ComicFile.FileType> entry : DROPPED_COMICS.entrySet()) {
            String expectedPath = registeredPath(entry.getKey());
            ComicFile row = registered.stream()
                    .filter(comic -> expectedPath.equals(comic.path))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError(
                            "no database row for " + expectedPath));
            assertEquals(entry.getValue(), row.fileType,
                    "wrong file type registered for " + entry.getKey());
        }
    }

    /** How an imported archive is represented in the database: relative to the library dir. */
    private static String registeredPath(String fileName) {
        return Path.of("unsorted", fileName).toString();
    }

    /**
     * Points the application at throwaway directories. The scheduler stays off so the test can
     * invoke the import directly without racing the other scheduled services, and the
     * dev-services Postgres gets a dedicated port so it neither collides with a developer
     * instance nor with the other IT profiles.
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
                    "quarkus.datasource.devservices.port", "55433",
                    "quarkus.hibernate-orm.schema-management.strategy", "drop-and-create");
        }
    }
}
