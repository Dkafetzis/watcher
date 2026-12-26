package io.universe;

import io.quarkus.runtime.Quarkus;
import io.quarkus.runtime.QuarkusApplication;
import io.quarkus.runtime.annotations.QuarkusMain;

import java.io.File;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

@QuarkusMain
public class Main {
    static void main(String... args) {
        Quarkus.run(Watcher.class, args);
    }

    public static class Watcher implements QuarkusApplication {

        private static final Logger LOGGER = Logger.getLogger(Watcher.class);

        @ConfigProperty(name = "work.directory", defaultValue = "./work")
        String workDirectory;

        @ConfigProperty(name = "library.directory", defaultValue = "./library")
        String libraryDirectory;

        @ConfigProperty(name = "watch.directory", defaultValue = "./watch")
        String watchDirectory;

        @Override
        public int run(String... args) {

            File workFile = new File(workDirectory);
            if (!workFile.exists()) {
                if (workFile.mkdirs()) {
                    LOGGER.info("Created work directory: " + workDirectory);
                } else {
                    LOGGER.info("Failed to create work directory: " + workDirectory);
                    Quarkus.asyncExit();
                    return 1;
                }
            } else if (!workFile.isDirectory()) {
                LOGGER.info("Work directory path is not a directory: " + workDirectory);
                Quarkus.asyncExit();
                return 1;
            } else {
                LOGGER.info("Using existing work directory: " + workDirectory);
            }

            File libFile = new File(libraryDirectory);
            if (!libFile.exists()) {
                if (libFile.mkdirs()) {
                    LOGGER.info("Created library directory: " + libraryDirectory);
                } else {
                    LOGGER.info("Failed to create library directory: " + libraryDirectory);
                    Quarkus.asyncExit();
                    return 1;
                }
            } else if (!libFile.isDirectory()) {
                LOGGER.info("Library directory path is not a directory: " + libraryDirectory);
                Quarkus.asyncExit();
                return 1;
            } else {
                LOGGER.info("Using existing library directory: " + libraryDirectory);
            }

            File watchFile = new File(watchDirectory);
            if (!watchFile.exists()) {
                if (watchFile.mkdirs()) {
                    LOGGER.info("Created watch directory: " + watchDirectory);
                } else {
                    LOGGER.info("Failed to create watch directory: " + watchDirectory);
                    Quarkus.asyncExit();
                    return 1;
                }
            } else if (!watchFile.isDirectory()) {
                LOGGER.info("Watch directory path is not a directory: " + watchDirectory);
                Quarkus.asyncExit();
                return 1;
            } else {
                LOGGER.info("Using existing watch directory: " + watchDirectory);
            }
            Quarkus.waitForExit();
            return 0;
        }
    }
}
