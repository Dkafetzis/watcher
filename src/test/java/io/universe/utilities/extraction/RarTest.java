package io.universe.utilities.extraction;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Unit tests for {@link Rar}. junrar is extract-only and no RAR encoder exists in the test
 * environment, so the happy path uses the small junrar sample archive fixture (contains
 * foo/bar.txt with content "baz\n"); failure paths verify the documented error-swallowing
 * behaviour of {@link Rar#extractRAR}.
 */
class RarTest {

    @TempDir
    Path tempDir;

    private Path copyFixture(String resourcePath, Path targetDir) throws IOException {
        Path target = targetDir.resolve(Path.of(resourcePath).getFileName().toString());
        try (InputStream in = getClass().getResourceAsStream(resourcePath)) {
            assertTrue(in != null, "missing test fixture: " + resourcePath);
            Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
        }
        return target;
    }

    @Test
    void extractRARExtractsArchiveContentsIntoDirectoryNamedAfterTheArchive() throws Exception {
        Path rar = copyFixture("/comics/sample-comic.rar", tempDir);
        Path workDir = Files.createDirectories(tempDir.resolve("work"));

        Rar.extractRAR(workDir.toString(), rar.toFile());

        Path destDir = workDir.resolve("sample-comic");
        assertTrue(Files.isDirectory(destDir), "extraction directory was not created");
        try (Stream<Path> paths = Files.walk(destDir)) {
            boolean foundBarTxt =
                    paths.anyMatch(
                            path -> {
                                if (!Files.isRegularFile(path)
                                        || !path.toString().endsWith("bar.txt")) {
                                    return false;
                                }
                                try {
                                    return Files.readString(path, StandardCharsets.UTF_8)
                                            .equals("baz\n");
                                } catch (IOException e) {
                                    return false;
                                }
                            });
            assertTrue(foundBarTxt, "expected foo/bar.txt with content 'baz' to be extracted");
        }
    }

    @Test
    void extractRARSwallowsErrorsForCorruptArchives() throws Exception {
        Path broken = tempDir.resolve("broken-comic.rar");
        Files.write(broken, "this is definitely not a RAR archive".getBytes(StandardCharsets.UTF_8));
        Path workDir = Files.createDirectories(tempDir.resolve("work"));

        assertDoesNotThrow(() -> Rar.extractRAR(workDir.toString(), broken.toFile()));
    }

    @Test
    void extractRARLeaksIllegalArgumentForMissingFiles() throws Exception {
        // Characterization test for a known gap: Rar.extractRAR only catches
        // RarException/IOException, but junrar validates its arguments up front and
        // throws IllegalArgumentException("the archive does not exit: ...") for a file
        // that does not exist. If extractRAR is hardened to swallow that case, update
        // this test to assertDoesNotThrow instead.
        Path workDir = Files.createDirectories(tempDir.resolve("work"));
        File missing = tempDir.resolve("never-downloaded.rar").toFile();

        assertThrows(
                IllegalArgumentException.class,
                () -> Rar.extractRAR(workDir.toString(), missing));
    }
}