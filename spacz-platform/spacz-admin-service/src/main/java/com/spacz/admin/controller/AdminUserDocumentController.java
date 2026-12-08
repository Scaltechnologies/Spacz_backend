package com.spacz.admin.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.spacz.admin.client.UserServiceClient;
import com.spacz.admin.config.OpenApiConfig;
import com.spacz.admin.entity.AuditAction;
import com.spacz.admin.security.AuthenticatedUser;
import com.spacz.admin.service.AuditService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Admins verifying students' ID proofs. ADMIN role only; every image view and decision is audited.
 */
@RestController
@RequestMapping("/api/admin/users/{userId}/documents")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
@Tag(name = "Admin - Student ID proofs", description = "View and verify students' ID proofs (audited)")
@SecurityRequirement(name = OpenApiConfig.BEARER)
public class AdminUserDocumentController {

    private static final Set<String> TYPES = Set.of("AADHAAR_FRONT", "AADHAAR_BACK", "PAN_CARD", "DRIVING_LICENCE",
            "PASSPORT", "VOTER_ID", "COLLEGE_ID");

    private final UserServiceClient userServiceClient;
    private final AuditService auditService;

    public record ReviewRequest(@NotNull @Pattern(regexp = "VERIFIED|REJECTED|PENDING") String status,
                                @Size(max = 300) String note) {
    }

    @GetMapping
    @Operation(summary = "A student's ID proofs (metadata)")
    public JsonNode list(@PathVariable Long userId) {
        return userServiceClient.documents(userId);
    }

    @GetMapping("/{type}/file")
    @Operation(summary = "One ID-proof image (never cached; audited)")
    public ResponseEntity<byte[]> file(@AuthenticationPrincipal AuthenticatedUser admin, @PathVariable Long userId,
                                       @PathVariable String type) {
        String t = requireType(type);
        ResponseEntity<byte[]> file = userServiceClient.documentFile(userId, t);
        auditService.record(admin, AuditAction.USER_DOCUMENT_VIEWED, "USER", userId, "Viewed " + t);
        MediaType contentType = file.getHeaders().getContentType();
        return ResponseEntity.ok()
                .contentType(contentType == null ? MediaType.APPLICATION_OCTET_STREAM : contentType)
                .cacheControl(CacheControl.noStore().cachePrivate())
                .header("X-Content-Type-Options", "nosniff")
                .body(file.getBody());
    }

    @PutMapping("/{type}/review")
    @Operation(summary = "Verify or reject an ID proof (a rejection needs a reason the student will see)")
    public JsonNode review(@AuthenticationPrincipal AuthenticatedUser admin, @PathVariable Long userId,
                           @PathVariable String type, @Valid @RequestBody ReviewRequest request) {
        String t = requireType(type);
        Map<String, Object> body = new HashMap<>();
        body.put("status", request.status());
        body.put("note", request.note());
        body.put("reviewerId", admin.userId());
        JsonNode result = userServiceClient.reviewDocument(userId, t, body);
        if (!"PENDING".equals(request.status())) {
            auditService.record(admin, "VERIFIED".equals(request.status()) ? AuditAction.USER_DOCUMENT_VERIFIED
                            : AuditAction.USER_DOCUMENT_REJECTED, "USER", userId,
                    t + ("REJECTED".equals(request.status()) ? " rejected: " + request.note() : " verified"));
        }
        return result;
    }

    private static String requireType(String type) {
        if (!TYPES.contains(type)) {
            throw new com.spacz.admin.exception.ResourceNotFoundException("Document type", type);
        }
        return type;
    }
}
