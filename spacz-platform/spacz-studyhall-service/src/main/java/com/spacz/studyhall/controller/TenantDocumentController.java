package com.spacz.studyhall.controller;

import com.spacz.studyhall.client.UserServiceClient;
import com.spacz.studyhall.config.OpenApiConfig;
import com.spacz.studyhall.dto.enrollment.TenantDocumentResponse;
import com.spacz.studyhall.security.AuthenticatedUser;
import com.spacz.studyhall.service.impl.TenantDocumentService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/studyhalls/{studyHallId}/enrollments/{enrollmentId}/documents")
@RequiredArgsConstructor
@Tag(name = "Tenant ID proofs", description = "A partner viewing the ID proofs of a current tenant (audited)")
@SecurityRequirement(name = OpenApiConfig.BEARER)
public class TenantDocumentController {

    private final TenantDocumentService service;

    @GetMapping
    @Operation(summary = "ID proofs of an active tenant (SPACZ accounts only)")
    public List<TenantDocumentResponse> list(@AuthenticationPrincipal AuthenticatedUser caller,
                                             @PathVariable Long studyHallId, @PathVariable Long enrollmentId) {
        return service.list(caller, studyHallId, enrollmentId);
    }

    @GetMapping("/{type}/file")
    @Operation(summary = "One ID-proof image (never cached; each view is audited)")
    public ResponseEntity<byte[]> file(@AuthenticationPrincipal AuthenticatedUser caller, @PathVariable Long studyHallId,
                                       @PathVariable Long enrollmentId, @PathVariable String type) {
        UserServiceClient.DocumentFile file = service.open(caller, studyHallId, enrollmentId, type);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(file.contentType()))
                .cacheControl(CacheControl.noStore().cachePrivate())
                .header("X-Content-Type-Options", "nosniff")
                .body(file.content());
    }
}
