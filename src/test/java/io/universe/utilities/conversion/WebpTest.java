package io.universe.utilities.conversion;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for {@link Webp}. WebP conversion is performed in-process via the webp4j library,
 * so all tests run unconditionally.
 */
class WebpTest {

    @TempDir
    Path tempDir;

    private Path copyFixture(String resourcePath, Path targetDir) throws IOException {
        Path target = targetDir.resolve(Path.of(resourcePath).getFileName().toString());
        try (InputStream in = getClass().getResourceAsStream(resourcePath)) {
            assertNotNull(in, "missing test fixture: " + resourcePath);
            Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
        }
        return target;
    }

    @Test
    void convertDirLeavesNonImageFilesUntouched() throws Exception {
        Path comicDir = Files.createDirectories(tempDir.resolve("Issue #1"));
        Path notes = comicDir.resolve("notes.txt");
        Files.write(notes, "keep me".getBytes());
        Path readme = Files.createDirectory(comicDir.resolve("meta")).resolve("readme.md");
        Files.writeString(readme, "# metadata");

        assertDoesNotThrow(() -> Webp.convertDir(comicDir.toFile()));

        assertTrue(Files.exists(notes), "non-image file should not be touched");
        assertArrayEquals("keep me".getBytes(), Files.readAllBytes(notes));
        assertTrue(Files.exists(readme), "nested non-image file should not be touched");
    }

    @Test
    void convertDirRecursesIntoNestedDirectoriesWithoutError() throws Exception {
        Path root = Files.createDirectories(tempDir.resolve("downloads"));
        Files.createDirectories(root.resolve("season-01/issue-001"));
        Files.writeString(root.resolve("season-01/issue-001/notes.txt"), "ignored");

        assertDoesNotThrow(() -> Webp.convertDir(root.toFile()));
        assertTrue(Files.exists(root.resolve("season-01/issue-001/notes.txt")));
    }

    @Test
    void convertDirConvertsImagesAndRemovesOriginals() throws Exception {
        Path comicDir = Files.createDirectories(tempDir.resolve("Issue #2"));
        Path png = copyFixture("/comics/page-01.png", comicDir);
        Path jpg = copyFixture("/comics/cover.jpg", comicDir);
        byte[] pngBytes = Files.readAllBytes(png);

        Webp.convertDir(comicDir.toFile());

        assertTrue(Files.isRegularFile(comicDir.resolve("page-01.webp")), "png should become webp");
        assertTrue(Files.isRegularFile(comicDir.resolve("cover.webp")), "jpg should become webp");
        assertFalse(Files.exists(png), "original png should be deleted after conversion");
        assertFalse(Files.exists(jpg), "original jpg should be deleted after conversion");
        // Sanity check that the fixture really was an image before conversion.
        assertTrue(pngBytes.length > 0);
    }

    @Test
    void convertDirIgnoresUnknownExtensions() throws Exception {
        Path comicDir = Files.createDirectories(tempDir.resolve("Issue #3"));
        Path archive = comicDir.resolve("sample-comic.cbz");
        copyFixture("/comics/sample-comic.cbz", comicDir);
        byte[] original = Files.readAllBytes(archive);

        Webp.convertDir(comicDir.toFile());

        assertTrue(Files.exists(archive), ".cbz files are not images and must survive");
        assertArrayEquals(original, Files.readAllBytes(archive));
    }
}