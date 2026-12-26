package io.universe.services;

import io.quarkus.scheduler.Scheduled;
import io.universe.entities.ComicFile;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

@ApplicationScoped
public class WatchDirService {

    @Inject
    ComicFile.ComicFileRepo comicFiles;

    private static final Logger LOGGER = Logger.getLogger(WatchDirService.class);

    /** Library sub-directory collecting freshly discovered comics before they get sorted. */
    private static final String UNSORTED_SUBDIRECTORY = "unsorted";

    /** Recognized comic archive extensions mapped to their entity file type. */
    private static final Map<String, ComicFile.FileType> COMIC_FILE_TYPES = Map.of(
            ".cbr", ComicFile.FileType.CBR,
            ".cbz", ComicFile.FileType.CBZ,
            ".cb7", ComicFile.FileType.CB7);

    @ConfigProperty(name = "library.directory", defaultValue = "./library")
    String libraryDirectory;

    @ConfigProperty(name = "watch.directory", defaultValue = "./watch")
    String watchDirectory;

    @Scheduled(every = "5s")
    @Transactional
    public void addFromWatchDir(){
        Path watch = Path.of(watchDirectory);
        if (!Files.isDirectory(watch)) {
            return;
        }
        Path unsorted = Path.of(libraryDirectory).resolve(UNSORTED_SUBDIRECTORY);
        try {
            Files.createDirectories(unsorted);
        } catch (IOException e) {
            LOGGER.errorf(e, "Cannot create the unsorted directory %s", unsorted);
            return;
        }

        try (Stream<Path> entries = Files.list(watch)) {
            entries.filter(Files::isRegularFile)
                    .filter(WatchDirService::isComicArchive)
                    .forEach(source -> ingest(source, unsorted));
        } catch (IOException e) {
            LOGGER.errorf(e, "Cannot list the watch directory %s", watch);
        }
    }

    /** Moves one comic archive into the unsorted directory and registers it in the database;
     * the stored path is relative to the library directory. */
    private void ingest(Path source, Path unsorted) {
        Path target = uniqueTargetIn(unsorted, source.getFileName().toString());
        try {
            Files.move(source, target);
        } catch (IOException e) {
            LOGGER.errorf(e, "Could not move %s into %s", source, target);
            return;
        }

        ComicFile comicFile = new ComicFile();
        comicFile.path = relativeToLibrary(target);
        comicFile.fileType = fileTypeOf(target);
        comicFile.toWebP = true;
        comicFile.unsorted = true;
        comicFiles.persist(comicFile);
        LOGGER.infof("Imported %s into %s", source, target);
    }

    /** Archive location as stored in the database: relative to the library directory. */
    private String relativeToLibrary(Path target) {
        return Path.of(libraryDirectory).toAbsolutePath().normalize()
                .relativize(target.toAbsolutePath().normalize()).toString();
    }

    /** True when the file carries one of the known comic archive extensions (.cbr/.cbz/.cb7). */
    private static boolean isComicArchive(Path candidate) {
        String name = candidate.getFileName().toString();
        int dot = name.lastIndexOf('.');
        return dot > 0 && COMIC_FILE_TYPES.containsKey(extensionOf(name));
    }

    /** Resolves the file type declared by the archive extension, or null when unknown. */
    private static ComicFile.FileType fileTypeOf(Path archive) {
        return COMIC_FILE_TYPES.get(extensionOf(archive.getFileName().toString()));
    }

    private static String extensionOf(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return fileName.substring(dot).toLowerCase(Locale.ROOT);
    }

    /** Picks a free filename in the target directory, appending " (n)" on name clashes. */
    private static Path uniqueTargetIn(Path directory, String fileName) {
        int dot = fileName.lastIndexOf('.');
        String base = dot > 0 ? fileName.substring(0, dot) : fileName;
        String extension = dot > 0 ? fileName.substring(dot) : "";
        Path candidate = directory.resolve(fileName);
        int suffix = 1;
        while (Files.exists(candidate)) {
            candidate = directory.resolve(base + " (" + suffix++ + ")" + extension);
        }
        return candidate;
    }
}
