package io.universe.utilities.extraction;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.stream.Stream;
import net.lingala.zip4j.ZipFile;
import net.lingala.zip4j.model.FileHeader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Unit tests for {@link Zip}: .cbz creation and extraction used by the watcher pipeline. */
class ZipTest {

    private static final String[] COMIC_PAGES = {"page-01.png", "page-02.png", "cover.jpg"};

    @TempDir
    Path tempDir;

    /** Copies a fixture from src/test/resources into a target directory. */
    private Path copyFixture(String resourcePath, Path targetDir) throws IOException {
        Path target = targetDir.resolve(Path.of(resourcePath).getFileName().toString());
        try (InputStream in = getClass().getResourceAsStream(resourcePath)) {
            assertTrue(in != null, "missing test fixture: " + resourcePath);
            Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
        }
        return target;
    }

    @Test
    void zipDirCreatesCbzWithAllComicPagesAndRemovesSourceDirectory() throws Exception {
        Path library = Files.createDirectories(tempDir.resolve("library"));
        Path issueDir = Files.createDirectories(tempDir.resolve("Amazing Spider-Man #1"));
        for (String page : COMIC_PAGES) {
            copyFixture("/comics/" + page, issueDir);
        }
        // Nested folder exercises the addFolder branch of Zip.zipDir.
        Path variantDir = Files.createDirectory(issueDir.resolve("Variant Covers"));
        copyFixture("/comics/page-01.png", variantDir);

        Zip.zipDir(library.toString(), issueDir.toFile());

        File cbz = library.resolve("Amazing Spider-Man #1.cbz").toFile();
        assertTrue(cbz.isFile(), "expected a .cbz archive in the library directory");
        try (ZipFile zipped = new ZipFile(cbz)) {
            List<String> entryNames =
                    zipped.getFileHeaders().stream().map(FileHeader::getFileName).toList();
            for (String page : COMIC_PAGES) {
                assertTrue(entryNames.contains(page), "archive is missing page: " + page);
            }
            assertTrue(
                    entryNames.stream().anyMatch(name -> name.startsWith("Variant Covers")),
                    "nested folder was not archived, entries: " + entryNames);
        }
        assertFalse(Files.exists(issueDir), "source directory should be deleted after zipping");
    }

    @Test
    void zipDirReplacesAnExistingArchiveOfTheSameName() throws Exception {
        Path library = Files.createDirectories(tempDir.resolve("library"));
        Path issueDir = Files.createDirectories(tempDir.resolve("X-Men #1"));
        copyFixture("/comics/cover.jpg", issueDir);

        // A stale archive left over from a previous run must be replaced, not appended to.
        Files.writeString(library.resolve("X-Men #1.cbz"), "stale leftover bytes");

        Zip.zipDir(library.toString(), issueDir.toFile());

        try (ZipFile zipped = new ZipFile(library.resolve("X-Men #1.cbz").toFile())) {
            List<String> entryNames =
                    zipped.getFileHeaders().stream().map(FileHeader::getFileName).toList();
            assertEquals(List.of("cover.jpg"), entryNames, "stale archive should be overwritten");
        }
    }

    @Test
    void unzipFileExtractsComicPagesIntoWorkDirectoryNamedAfterTheArchive() throws Exception {
        Path cbz = copyFixture("/comics/sample-comic.cbz", tempDir);
        Path workDir = Files.createDirectories(tempDir.resolve("work"));

        Zip.unzipFile(workDir.toString(), cbz.toFile());

        Path extractedDir = workDir.resolve("sample-comic");
        for (String page : COMIC_PAGES) {
            Path extracted = extractedDir.resolve(page);
            assertTrue(Files.isRegularFile(extracted), "expected extracted file: " + page);
            byte[] expected =
                    getClass().getResourceAsStream("/comics/" + page).readAllBytes();
            assertArrayEquals(expected, Files.readAllBytes(extracted), "content mismatch: " + page);
        }
    }

    @Test
    void unzipFileSwallowsErrorsForMissingArchive() throws Exception {
        Path workDir = Files.createDirectories(tempDir.resolve("work"));
        File missing = tempDir.resolve("never-downloaded.cbz").toFile();

        // zip4j reports the failure via ZipException(IOException), which unzipFile catches
        // and logs; zip4j may still have created the empty output directory, so we only
        // require that no comic pages materialise.
        assertDoesNotThrow(() -> Zip.unzipFile(workDir.toString(), missing));
        try (Stream<Path> files = Files.walk(workDir)) {
            assertEquals(
                    0,
                    files.filter(Files::isRegularFile).count(),
                    "no files should be extracted for a missing archive");
        }
    }
}