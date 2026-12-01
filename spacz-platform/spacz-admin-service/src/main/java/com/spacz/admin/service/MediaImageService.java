package com.spacz.admin.service;

import com.spacz.admin.dto.MediaUploadResponse;
import com.spacz.admin.exception.BusinessRuleException;
import com.spacz.admin.exception.ResourceNotFoundException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Images uploaded by admins for offers and announcements. Validated by content (JPEG or PNG magic bytes, not the
 * file name or the declared type), stored under a random name on the media volume and served publicly from
 * {@code GET /api/media/admin/{year}/{file}}.
 */
@Slf4j
@Service
public class MediaImageService {

    public static final String PUBLIC_PREFIX = "/api/media/admin/";
    private static final byte[] JPEG_MAGIC = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF};
    private static final byte[] PNG_MAGIC = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
    private static final Pattern YEAR = Pattern.compile("^\\d{4}$");
    private static final Pattern FILE = Pattern.compile("^[0-9a-f]{32}\\.(jpg|png)$");

    private final Path root;
    private final long maxBytes;
    private final Clock clock;

    public MediaImageService(@Value("${spacz.storage.media-dir:./data/admin-media}") String mediaDir,
                             @Value("${spacz.storage.max-image-bytes:1887436}") long maxBytes,
                             Clock clock) throws IOException {
        this.root = Path.of(mediaDir).toAbsolutePath().normalize();
        this.maxBytes = maxBytes;
        this.clock = clock;
        Files.createDirectories(root);
        log.info("Admin media stored in {}", root);
    }

    public long maxBytes() {
        return maxBytes;
    }

    public MediaUploadResponse upload(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new BusinessRuleException("EMPTY_FILE", "Choose an image to upload");
        }
        if (file.getSize() > maxBytes) {
            throw new BusinessRuleException("FILE_TOO_LARGE", "The image must be at most " + (maxBytes / 1024) + " KB");
        }
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw new BusinessRuleException("UPLOAD_FAILED", "The image could not be read. Please try again.");
        }
        String extension = startsWith(bytes, JPEG_MAGIC) ? "jpg" : startsWith(bytes, PNG_MAGIC) ? "png" : null;
        if (extension == null) {
            throw new BusinessRuleException("UNSUPPORTED_FILE_TYPE", "Only JPEG and PNG images are allowed");
        }
        String year = String.valueOf(LocalDate.now(clock).getYear());
        String name = UUID.randomUUID().toString().replace("-", "") + "." + extension;
        Path target = resolve(year, name);
        try {
            Files.createDirectories(target.getParent());
            Path temp = Files.createTempFile(target.getParent(), ".upload-", ".tmp");
            try {
                Files.write(temp, bytes);
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (IOException e) {
            log.error("Could not store an admin image: {}", e.getMessage());
            throw new BusinessRuleException("UPLOAD_FAILED", "The image could not be saved. Please try again.");
        }
        return new MediaUploadResponse(PUBLIC_PREFIX + year + "/" + name, contentType(extension), bytes.length);
    }

    public record StoredImage(String contentType, long sizeBytes, InputStream content) {
    }

    public StoredImage open(String year, String file) {
        if (!YEAR.matcher(year).matches() || !FILE.matcher(file).matches()) {
            throw new ResourceNotFoundException("Image not found");
        }
        Path path = resolve(year, file);
        try {
            return new StoredImage(contentType(file.substring(file.lastIndexOf('.') + 1)), Files.size(path),
                    Files.newInputStream(path));
        } catch (IOException e) {
            throw new ResourceNotFoundException("Image not found");
        }
    }

    private Path resolve(String year, String file) {
        Path path = root.resolve(year).resolve(file).normalize();
        if (!path.startsWith(root)) {
            throw new ResourceNotFoundException("Image not found");
        }
        return path;
    }

    private static String contentType(String extension) {
        return "png".equals(extension) ? "image/png" : "image/jpeg";
    }

    private static boolean startsWith(byte[] bytes, byte[] prefix) {
        return bytes.length >= prefix.length && Arrays.equals(Arrays.copyOf(bytes, prefix.length), prefix);
    }
}
