package com.spacz.admin.service;

import com.spacz.admin.dto.MediaUploadResponse;
import com.spacz.admin.exception.BusinessRuleException;
import com.spacz.admin.exception.ResourceNotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MediaImageServiceTest {

    private static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 1, 2, 3};
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 9, 9};

    @TempDir
    Path dir;
    private MediaImageService service;

    @BeforeEach
    void setUp() throws IOException {
        service = new MediaImageService(dir.toString(), 1024,
                Clock.fixed(Instant.parse("2026-11-30T10:00:00Z"), ZoneOffset.UTC));
    }

    @Test
    void storesAJpegUnderARandomNameAndServesItBack() throws IOException {
        MediaUploadResponse saved = service.upload(new MockMultipartFile("file", "banner.png", "image/png", JPEG));

        assertThat(saved.path()).matches("/api/media/admin/2026/[0-9a-f]{32}\\.jpg");
        assertThat(saved.contentType()).isEqualTo("image/jpeg");
        String file = saved.path().substring(saved.path().lastIndexOf('/') + 1);
        MediaImageService.StoredImage image = service.open("2026", file);
        try (var in = image.content()) {
            assertThat(in.readAllBytes()).isEqualTo(JPEG);
        }
    }

    @Test
    void acceptsPng() {
        assertThat(service.upload(new MockMultipartFile("file", "x", "image/png", PNG)).path()).endsWith(".png");
    }

    @Test
    void rejectsFilesThatAreNotImagesWhateverTheirName() {
        assertThatThrownBy(() -> service.upload(new MockMultipartFile("file", "photo.jpg", "image/jpeg", "<svg/>".getBytes())))
                .isInstanceOf(BusinessRuleException.class)
                .extracting("errorCode").isEqualTo("UNSUPPORTED_FILE_TYPE");
    }

    @Test
    void rejectsOversizedAndEmptyFiles() {
        assertThatThrownBy(() -> service.upload(new MockMultipartFile("file", "big.jpg", "image/jpeg", new byte[2048])))
                .isInstanceOf(BusinessRuleException.class)
                .extracting("errorCode").isEqualTo("FILE_TOO_LARGE");
        assertThatThrownBy(() -> service.upload(new MockMultipartFile("file", "empty.jpg", "image/jpeg", new byte[0])))
                .isInstanceOf(BusinessRuleException.class)
                .extracting("errorCode").isEqualTo("EMPTY_FILE");
    }

    @Test
    void neverServesFilesOutsideTheMediaFolder() {
        assertThatThrownBy(() -> service.open("..", "secret.jpg")).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.open("2026", "../../etc/passwd")).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.open("2026", "0123456789abcdef0123456789abcdef.jpg"))
                .isInstanceOf(ResourceNotFoundException.class);
    }
}
