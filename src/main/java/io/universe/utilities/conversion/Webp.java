package io.universe.utilities.conversion;

import dev.matrixlab.webp4j.WebPCodec;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import org.apache.commons.io.FilenameUtils;
import org.jboss.logging.Logger;

public class Webp {

    private static final Logger LOGGER = Logger.getLogger(Webp.class);

    private static final Pattern pattern = Pattern.compile("jpe?g|png|jpeg");

    private static final float QUALITY = 80f;

    private static void convertToWebP(File imageFile, File targetFile) {
        try {
            BufferedImage image = ImageIO.read(imageFile);
            if (image == null) {
                LOGGER.error("File is not a readable image: " + imageFile.getName());
                return;
            }
            byte[] webpData = WebPCodec.encodeImage(image, QUALITY);
            Files.write(targetFile.toPath(), webpData);
            if (!imageFile.delete()) {
                LOGGER.info("Failed to delete file " + imageFile.getName());
            }
        } catch (Exception error) {
            LOGGER.error("Failed to convert " + imageFile.getName() + " to WebP", error);
        }
    }

    public static void convertDir(File dir) {
        LOGGER.info("Starting conversion of directory: " + dir);
        for (File file : Objects.requireNonNull(dir.listFiles())) {
            if (file.isDirectory()) {
                convertDir(file);
            } else {
                Matcher matcher = pattern.matcher(FilenameUtils.getExtension(file.getName()));
                if (matcher.find()) {
                    LOGGER.info("Converting file: " + file.getName());
                    convertToWebP(
                            file,
                            new File(file.getParent() + File.separator + FilenameUtils.getBaseName(file.getName())
                                    + ".webp"));
                } else {
                    LOGGER.info(file.getName() + " Is not an image file, skipping.");
                }
            }
        }
        LOGGER.info("Directory conversion complete.");
    }
}