package com.spacz.user.controller.internal;

import com.spacz.user.config.OpenApiConfig;
import com.spacz.user.dto.DocumentReviewRequest;
import com.spacz.user.dto.UserDocumentResponse;
import com.spacz.user.entity.UserDocument;
import com.spacz.user.service.UserDocumentService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * A student's ID proofs for other services. The caller decides who may see them: studyhall-service only for a
 * partner's own active tenant, admin-service only for admins. Nothing here is reachable through the gateway.
 */
@RestController
@RequestMapping("/internal/users/{userId}/documents")
@RequiredArgsConstructor
@Tag(name = "Internal - User documents", description = "ID proofs for studyhall-service (tenant check) and admin-service (verification)")
@SecurityRequirement(name = OpenApiConfig.INTERNAL_KEY)
public class InternalUserDocumentController {

    private final UserDocumentService documentService;

    @GetMapping
    @Operation(summary = "A student's documents (metadata)")
    public List<UserDocumentResponse> list(@PathVariable Long userId) {
        return documentService.list(userId);
    }

    @GetMapping("/{type}/file")
    @Operation(summary = "A document image (never cached)")
    public ResponseEntity<InputStreamResource> file(@PathVariable Long userId, @PathVariable UserDocument.Type type) {
        UserDocumentService.StoredFile stored = documentService.open(userId, type);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(stored.contentType()))
                .contentLength(stored.sizeBytes())
                .cacheControl(CacheControl.noStore().cachePrivate())
                .body(new InputStreamResource(stored.content()));
    }

    @PutMapping("/{type}/review")
    @Operation(summary = "Record an admin's verification decision")
    public UserDocumentResponse review(@PathVariable Long userId, @PathVariable UserDocument.Type type,
                                       @Valid @RequestBody DocumentReviewRequest request) {
        return documentService.review(userId, type, request);
    }
}
