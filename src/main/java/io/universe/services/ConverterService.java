package io.universe.services;

import io.quarkus.scheduler.Scheduled;
import io.universe.entities.ComicFile;
import io.universe.utilities.conversion.Webp;
import io.universe.utilities.extraction.Rar;
import io.universe.utilities.extraction.Zip;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import org.apache.commons.io.FileUtils;
import org.apache.commons.io.FilenameUtils;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;

@ApplicationScoped
public class ConverterService {

    @Inject
    ComicFile.ComicFileRepo comicFiles;

    private static final Logger LOGGER = Logger.getLogger(ConverterService.class);

    @ConfigProperty(name = "work.directory", defaultValue = "./work")
    String workDirectory;

    @ConfigProperty(name = "library.directory", defaultValue = "./library")
    String libraryDirectory;

    /**
     * Repacks every registered non-CBZ comic as a CBZ next to the original archive and points
     * the database row at the new file. CB7 files are skipped until a 7z extractor is
     * available, and a conversion is skipped when a CBZ with the target name already exists.
     */
    @Scheduled(every = "10s")
    @Transactional
    public void convertToCBZ(){
        List<ComicFile> unconverted = comicFiles.getNonCBZs();
        for (ComicFile comic : unconverted) {
            try {
                convertToCBZ(comic);
            } catch (IOException | RuntimeException e) {
                LOGGER.errorf(e, "Could not convert %s to CBZ", comic.path);
            }
        }
    }

    private void convertToCBZ(ComicFile comic) throws IOException {
        if (comic.fileType == ComicFile.FileType.CB7) {
            LOGGER.warnf("No CB7 (7z) extractor available yet, skipping %s", comic.path);
            return;
        }
        Path source = resolveInLibrary(comic);
        if (!Files.isRegularFile(source)) {
            LOGGER.warnf("Database references a missing file, skipping: %s", comic.path);
            return;
        }

        String baseName = baseNameOf(source);
        Path targetCbz = source.resolveSibling(baseName + ".cbz");
        if (Files.exists(targetCbz)) {
            LOGGER.warnf("%s already exists, skipping the conversion of %s",
                    targetCbz.getFileName(), comic.path);
            return;
        }

        File extracted = cleanWorkDir(baseName);
        // Remaining non-CB7 types are RAR archives.
        Rar.extractRAR(workDirectory, source.toFile());
        if (!hasPages(extracted)) {
            LOGGER.errorf("Extracting %s produced no pages", comic.path);
            return;
        }

        Zip.zipDir(source.getParent().toString(), extracted);
        if (!hasContent(targetCbz)) {
            LOGGER.errorf("Re-packing %s as CBZ failed", comic.path);
            return;
        }
        Files.delete(source);

        String previousPath = comic.path;
        comic.path = relativeToLibrary(targetCbz);
        comic.fileType = ComicFile.FileType.CBZ;
        comic.toWebP = true;
        LOGGER.infof("Converted %s to %s", previousPath, comic.path);
    }

    /**
     * Converts the image pages of every CBZ still flagged {@code toWebP} to WebP and re-packs
     * the archive in place. Successfully converted rows have the flag cleared; rows whose flag
     * is unset or false are left untouched.
     */
    @Scheduled(every = "10s")
    @Transactional
    public void convertToWebP(){
        List<ComicFile> cbzs = comicFiles.getCBZs();
        for (ComicFile comic : cbzs) {
            if (!Boolean.TRUE.equals(comic.toWebP)) {
                continue;
            }
            try {
                convertToWebP(comic);
                comic.toWebP = false;
            } catch (IOException | RuntimeException e) {
                LOGGER.errorf(e, "Could not convert %s to WebP", comic.path);
            }
        }
    }

    private void convertToWebP(ComicFile comic) throws IOException {
        Path source = resolveInLibrary(comic);
        if (!Files.isRegularFile(source)) {
            LOGGER.warnf("Database references a missing file, skipping: %s", comic.path);
            return;
        }

        String baseName = baseNameOf(source);
        File extracted = cleanWorkDir(baseName);
        Zip.unzipFile(workDirectory, source.toFile());
        if (!hasPages(extracted)) {
            LOGGER.errorf("Extracting %s produced no pages", comic.path);
            return;
        }
        Webp.convertDir(extracted);

        // Re-pack inside the work directory first and only replace the source CBZ once the
        // new archive has been verified, so a failed conversion never destroys the original.
        Path stagedCbz = Path.of(workDirectory).resolve(baseName + ".cbz");
        Zip.zipDir(workDirectory, extracted);
        if (!hasContent(stagedCbz)) {
            LOGGER.errorf("Re-packing %s with WebP pages failed", comic.path);
            return;
        }
        Files.move(stagedCbz, source, StandardCopyOption.REPLACE_EXISTING);

        comic.toWebP = false;
        LOGGER.infof("Converted the pages of %s to WebP", comic.path);
    }

    /** Resolves a database path (stored relative to the library directory) against the disk. */
    private Path resolveInLibrary(ComicFile comic) {
        return Path.of(libraryDirectory).resolve(comic.path);
    }

    /** Expresses a library file as stored in the database: relative to the library directory. */
    private String relativeToLibrary(Path target) {
        return Path.of(libraryDirectory).toAbsolutePath().normalize()
                .relativize(target.toAbsolutePath().normalize()).toString();
    }

    /** Removes leftovers of previous runs and returns the fresh work-directory page folder. */
    private File cleanWorkDir(String baseName) {
        Path work = Path.of(workDirectory);
        FileUtils.deleteQuietly(work.resolve(baseName).toFile());
        FileUtils.deleteQuietly(work.resolve(baseName + ".cbz").toFile());
        return work.resolve(baseName).toFile();
    }

    private static String baseNameOf(Path file) {
        return FilenameUtils.getBaseName(file.getFileName().toString());
    }

    /** True when the extraction directory exists and holds at least one entry. */
    private static boolean hasPages(File directory) {
        File[] contents = directory.listFiles();
        return directory.isDirectory() && contents != null && contents.length > 0;
    }

    private static boolean hasContent(Path candidate) {
        try {
            return Files.isRegularFile(candidate) && Files.size(candidate) > 0;
        } catch (IOException e) {
            return false;
        }
    }
}
