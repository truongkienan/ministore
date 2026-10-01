package com.ministore.catalog.service;

import com.ministore.catalog.config.StorageProperties;
import com.ministore.common.exception.BadRequestException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.UUID;

/**
 * Writes uploads to the local media volume and hands back a RELATIVE url.
 *
 * Two rules here are security, not tidiness:
 *
 * 1. The client's filename is never used. It is attacker-controlled, and a name
 *    like ../../src/main/resources/application.yml escapes the media root. The
 *    stored name is a fresh UUID.
 *
 * 2. The content type is sniffed from the first bytes, never read from the
 *    Content-Type header, which the client sets and can lie about. These files
 *    are served back from our own origin, so an HTML file accepted as image/png
 *    would be stored XSS running with the viewer's session.
 */
@Service
public class ImageStorageService {

    private static final Logger log = LoggerFactory.getLogger(ImageStorageService.class);

    /** Served under this prefix; see WebMvcConfig. Relative so the host can change. */
    public static final String URL_PREFIX = "/media/products/";

    private final Path productsDir;
    private final long maxBytes;

    public ImageStorageService(StorageProperties properties) throws IOException {
        Path root = Path.of(properties.mediaPath()).toAbsolutePath().normalize();
        this.productsDir = root.resolve("products");
        this.maxBytes = properties.maxFileSizeBytes();
        Files.createDirectories(productsDir);
        log.info("Product images stored under {}", productsDir);
    }

    public String store(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new BadRequestException("EMPTY_FILE", "No file was uploaded.");
        }
        if (file.getSize() > maxBytes) {
            throw new BadRequestException("FILE_TOO_LARGE",
                "Images must be at most " + (maxBytes / 1024 / 1024) + " MB.");
        }

        String extension = extensionOf(readHeader(file));
        String filename = UUID.randomUUID() + extension;
        Path target = productsDir.resolve(filename);

        try (InputStream in = file.getInputStream()) {
            Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ex) {
            throw new IllegalStateException("Could not write " + filename, ex);
        }

        log.info("Stored image {} ({} bytes)", filename, file.getSize());
        return URL_PREFIX + filename;
    }

    /**
     * Best effort. Called after the row is deleted, never before: a crash between
     * the two leaks one file, whereas deleting first would leave a row pointing at
     * nothing if the transaction then rolled back.
     */
    public void delete(String url) {
        if (url == null || !url.startsWith(URL_PREFIX)) {
            return;
        }
        Path target = productsDir.resolve(url.substring(URL_PREFIX.length())).normalize();

        // Defence in depth: the name came from our own database, but a stored value
        // is still data, and data is never trusted to stay inside its directory.
        if (!target.startsWith(productsDir)) {
            log.warn("Refusing to delete {} — outside the media root", target);
            return;
        }
        try {
            Files.deleteIfExists(target);
        } catch (IOException ex) {
            log.warn("Could not delete {}: {}", target, ex.getMessage());
        }
    }

    private byte[] readHeader(MultipartFile file) {
        try (InputStream in = file.getInputStream()) {
            return in.readNBytes(12);
        } catch (IOException ex) {
            throw new BadRequestException("UNREADABLE_FILE", "The upload could not be read.");
        }
    }

    /** Magic bytes, not the Content-Type header. */
    private String extensionOf(byte[] head) {
        if (head.length >= 3
            && (head[0] & 0xFF) == 0xFF && (head[1] & 0xFF) == 0xD8 && (head[2] & 0xFF) == 0xFF) {
            return ".jpg";
        }
        if (head.length >= 8
            && (head[0] & 0xFF) == 0x89 && head[1] == 'P' && head[2] == 'N' && head[3] == 'G') {
            return ".png";
        }
        if (head.length >= 12
            && head[0] == 'R' && head[1] == 'I' && head[2] == 'F' && head[3] == 'F'
            && head[8] == 'W' && head[9] == 'E' && head[10] == 'B' && head[11] == 'P') {
            return ".webp";
        }
        throw new BadRequestException("UNSUPPORTED_IMAGE_TYPE",
            "Only JPEG, PNG and WebP images are accepted.");
    }
}
