package com.spacz.studyhall.service.impl;

import com.spacz.studyhall.audit.AuditEvents;
import com.spacz.studyhall.client.UserServiceClient;
import com.spacz.studyhall.dto.enrollment.TenantDocumentResponse;
import com.spacz.studyhall.entity.Enrollment;
import com.spacz.studyhall.entity.EnrollmentStatus;
import com.spacz.studyhall.exception.ResourceNotFoundException;
import com.spacz.studyhall.incharge.InchargeGuard;
import com.spacz.studyhall.repository.EnrollmentRepository;
import com.spacz.studyhall.security.AuthenticatedUser;
import com.spacz.studyhall.service.support.VendorAccess;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Lets a partner (or an incharge with access to the seat) see the ID proofs of a student who is <b>currently</b>
 * their tenant — an ACTIVE enrollment linked to a SPACZ account in one of their halls. Anyone else, past tenants
 * and walk-in guests get 404. Every image view is audited.
 */
@Service
@RequiredArgsConstructor
public class TenantDocumentService {

    private static final Map<String, String> LABELS = Map.of(
            "AADHAAR_FRONT", "Aadhaar (front)",
            "AADHAAR_BACK", "Aadhaar (back)",
            "PAN_CARD", "PAN card",
            "DRIVING_LICENCE", "Driving licence",
            "PASSPORT", "Passport",
            "VOTER_ID", "Voter ID",
            "COLLEGE_ID", "College ID");

    private final VendorAccess vendorAccess;
    private final EnrollmentRepository enrollments;
    private final UserServiceClient users;
    private final AuditEvents auditEvents;

    @Transactional(readOnly = true)
    public List<TenantDocumentResponse> list(AuthenticatedUser caller, Long hallId, Long enrollmentId) {
        Enrollment tenant = activeTenant(caller, hallId, enrollmentId);
        String base = "/api/studyhalls/" + hallId + "/enrollments/" + enrollmentId + "/documents/";
        return users.findDocuments(tenant.getUserId()).stream()
                .filter(d -> LABELS.containsKey(d.documentType()))
                .map(d -> new TenantDocumentResponse(d.documentType(), LABELS.get(d.documentType()),
                        d.verificationStatus(), d.uploadedAt(), base + d.documentType() + "/file"))
                .toList();
    }

    @Transactional(readOnly = true)
    public UserServiceClient.DocumentFile open(AuthenticatedUser caller, Long hallId, Long enrollmentId, String type) {
        if (!LABELS.containsKey(type)) {
            throw new ResourceNotFoundException("Document", type);
        }
        Enrollment tenant = activeTenant(caller, hallId, enrollmentId);
        UserServiceClient.DocumentFile file = users.openDocument(tenant.getUserId(), type);
        auditEvents.record(caller, "TENANT_DOCUMENT_VIEWED", "ENROLLMENT", enrollmentId,
                "Viewed " + LABELS.get(type) + " of student #" + tenant.getUserId() + " (tenant of hall #" + hallId + ")");
        return file;
    }

    private Enrollment activeTenant(AuthenticatedUser caller, Long hallId, Long enrollmentId) {
        vendorAccess.ownedHall(caller.userId(), hallId);
        InchargeGuard.requireHall(hallId);
        Enrollment e = enrollments.findByIdAndStudyHallId(enrollmentId, hallId)
                .filter(InchargeGuard::allowsEnrollment)
                .orElseThrow(() -> new ResourceNotFoundException("Enrollment", enrollmentId));
        if (e.getUserId() == null || e.getStatus() != EnrollmentStatus.ACTIVE) {
            // Walk-in guests have no SPACZ documents; past tenants' documents are no longer the partner's business.
            throw new ResourceNotFoundException("No ID proofs are available for this tenant");
        }
        return e;
    }
}
