package com.spacz.studyhall.incharge;

import com.spacz.studyhall.client.AuthServiceClient;
import com.spacz.studyhall.entity.Floor;
import com.spacz.studyhall.entity.StudyHall;
import com.spacz.studyhall.entity.VendorProfile;
import com.spacz.studyhall.exception.BusinessRuleException;
import com.spacz.studyhall.exception.ResourceNotFoundException;
import com.spacz.studyhall.repository.FloorRepository;
import com.spacz.studyhall.repository.StudyHallRepository;
import com.spacz.studyhall.service.support.VendorAccess;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Owner-side management of incharges (only the owning vendor reaches this; the controller is VENDOR-only).
 * Logins live in auth-service; the incharge's profile and assignments live here. Every change is checked
 * again on the incharge's next request ({@link InchargeAccessInterceptor}), so it takes effect immediately.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class InchargeService {

    public static final String PIN = "^\\d{4}$";
    public static final String PHONE = "^\\+?[0-9][0-9 -]{6,18}$";

    private final InchargeRepository inchargeRepository;
    private final StudyHallRepository studyHallRepository;
    private final FloorRepository floorRepository;
    private final VendorAccess vendorAccess;
    private final AuthServiceClient authServiceClient;

    // ------------------------------------------------------------------ DTOs

    @Schema(description = "A study hall the incharge works in: the whole hall (no floorIds) or only the listed floors")
    public record AssignmentRequest(@NotNull Long studyHallId, @Size(max = 200) List<@NotNull Long> floorIds) {
    }

    public record CreateInchargeRequest(@NotBlank @Size(max = 120) String name,
                                        @Email @Size(max = 254) String email,
                                        @Pattern(regexp = PHONE, message = "must be a valid phone number") String phone,
                                        @NotBlank @Pattern(regexp = PIN, message = "must be exactly 4 digits") String pin,
                                        @NotEmpty @Size(max = 100) List<@Valid @NotNull AssignmentRequest> assignments) {
        @Override
        public String toString() {
            return "CreateInchargeRequest[name=" + name + "]";
        }
    }

    public record UpdateInchargeRequest(@NotBlank @Size(max = 120) String name,
                                        @Email @Size(max = 254) String email,
                                        @Pattern(regexp = PHONE, message = "must be a valid phone number") String phone,
                                        @NotEmpty @Size(max = 100) List<@Valid @NotNull AssignmentRequest> assignments) {
    }

    public record PinRequest(@NotBlank @Pattern(regexp = PIN, message = "must be exactly 4 digits") String pin) {
        @Override
        public String toString() {
            return "PinRequest[]";
        }
    }

    public record StatusRequest(@NotNull InchargeStatus status) {
    }

    public record FloorRef(Long floorId, String name, Integer floorNumber) {
    }

    public record AssignmentResponse(Long studyHallId, String studyHallName, boolean wholeHall, List<FloorRef> floors) {
    }

    public record InchargeResponse(Long id, Long accountId, String name, String email, String phone, InchargeStatus status,
                                   List<AssignmentResponse> assignments, Instant createdAt, Instant updatedAt) {
    }

    public record InchargeProfile(Long inchargeId, String name, String email, String phone, Long ownerId,
                                  String ownerBusinessName, List<AssignmentResponse> assignments) {
    }

    // ------------------------------------------------------------------ owner

    @Transactional(readOnly = true)
    public List<InchargeResponse> list(Long vendorId) {
        vendorAccess.vendor(vendorId);
        return inchargeRepository.findByVendorIdOrderByCreatedAtDesc(vendorId).stream().map(this::toResponse).toList();
    }

    @Transactional(readOnly = true)
    public InchargeResponse get(Long vendorId, Long id) {
        return toResponse(owned(vendorId, id));
    }

    @Transactional
    public InchargeResponse create(Long vendorId, CreateInchargeRequest request) {
        vendorAccess.writableVendor(vendorId);
        Map<Long, Set<Long>> assignments = validate(vendorId, request.assignments());
        requireIdentifier(request.email(), request.phone());
        AuthServiceClient.InchargeAccount account = authServiceClient.createIncharge(vendorId, blankToNull(request.email()),
                blankToNull(request.phone()), request.pin());
        try {
            Incharge incharge = Incharge.of(vendorId, account.id(), request.name().trim(), account.email(), account.phone());
            apply(incharge, assignments);
            Incharge saved = inchargeRepository.saveAndFlush(incharge);
            log.info("Vendor {} created incharge {} (account {})", vendorId, saved.getId(), account.id());
            return toResponse(saved);
        } catch (RuntimeException ex) {
            // do not leave a working login without its incharge record
            try {
                authServiceClient.setStatus(vendorId, account.id(), "DISABLED");
            } catch (RuntimeException cleanup) {
                log.error("Could not disable orphan incharge account {} after a failed create", account.id(), cleanup);
            }
            throw ex;
        }
    }

    @Transactional
    public InchargeResponse update(Long vendorId, Long id, UpdateInchargeRequest request) {
        vendorAccess.writableVendor(vendorId);
        Incharge incharge = editable(vendorId, id);
        Map<Long, Set<Long>> assignments = validate(vendorId, request.assignments());
        requireIdentifier(request.email(), request.phone());
        String email = blankToNull(request.email());
        String phone = blankToNull(request.phone());
        incharge.setName(request.name().trim());
        // remove the old rows first: Hibernate would otherwise insert the new ones before deleting the old ones
        incharge.getAssignments().clear();
        inchargeRepository.saveAndFlush(incharge);
        apply(incharge, assignments);
        Incharge saved = inchargeRepository.saveAndFlush(incharge);
        // login details last: if auth-service refuses (e.g. email in use), the whole change rolls back
        AuthServiceClient.InchargeAccount account = authServiceClient.updateContact(vendorId, incharge.getAccountId(), email, phone);
        saved.setEmail(account.email());
        saved.setPhone(account.phone());
        return toResponse(saved);
    }

    @Transactional
    public InchargeResponse resetPin(Long vendorId, Long id, String pin) {
        vendorAccess.writableVendor(vendorId);
        Incharge incharge = editable(vendorId, id);
        authServiceClient.resetPin(vendorId, incharge.getAccountId(), pin);
        return toResponse(incharge);
    }

    /** ACTIVE or INACTIVE (deactivated). REVOKED goes through {@link #revoke}. */
    @Transactional
    public InchargeResponse setStatus(Long vendorId, Long id, InchargeStatus status) {
        vendorAccess.writableVendor(vendorId);
        if (status == InchargeStatus.REVOKED) {
            return revoke(vendorId, id);
        }
        Incharge incharge = editable(vendorId, id);
        if (incharge.getStatus() != status) {
            incharge.setStatus(status);
            inchargeRepository.saveAndFlush(incharge);
            authServiceClient.setStatus(vendorId, incharge.getAccountId(), status == InchargeStatus.ACTIVE ? "ACTIVE" : "SUSPENDED");
        }
        return toResponse(incharge);
    }

    /** Access revoked for good: the login is disabled (its email/phone can be reused for a new incharge). */
    @Transactional
    public InchargeResponse revoke(Long vendorId, Long id) {
        vendorAccess.writableVendor(vendorId);
        Incharge incharge = editable(vendorId, id);
        incharge.setStatus(InchargeStatus.REVOKED);
        inchargeRepository.saveAndFlush(incharge);
        authServiceClient.setStatus(vendorId, incharge.getAccountId(), "DISABLED");
        return toResponse(incharge);
    }

    // ------------------------------------------------------------------ the incharge itself

    @Transactional(readOnly = true)
    public InchargeProfile me(Long ownerId, Long accountId) {
        Incharge incharge = inchargeRepository.findByAccountId(accountId)
                .filter(i -> i.getVendorId().equals(ownerId))
                .orElseThrow(() -> new ResourceNotFoundException("Incharge", accountId));
        VendorProfile owner = vendorAccess.vendor(ownerId);
        return new InchargeProfile(incharge.getId(), incharge.getName(), incharge.getEmail(), incharge.getPhone(), ownerId,
                owner.displayName(), toResponse(incharge).assignments());
    }

    // ------------------------------------------------------------------ helpers

    private Incharge owned(Long vendorId, Long id) {
        return inchargeRepository.findByIdAndVendorId(id, vendorId)
                .orElseThrow(() -> new ResourceNotFoundException("Incharge", id));
    }

    private Incharge editable(Long vendorId, Long id) {
        Incharge incharge = owned(vendorId, id);
        if (incharge.getStatus() == InchargeStatus.REVOKED) {
            throw new BusinessRuleException("INCHARGE_REVOKED", "This incharge's access was revoked. Create a new incharge instead.");
        }
        return incharge;
    }

    /** Every hall must be the owner's and every floor must belong to its hall. Returns hall -> floors (empty = whole hall). */
    private Map<Long, Set<Long>> validate(Long vendorId, List<AssignmentRequest> requests) {
        Map<Long, Set<Long>> result = new LinkedHashMap<>();
        for (AssignmentRequest r : requests) {
            vendorAccess.ownedHall(vendorId, r.studyHallId());
            Set<Long> floors = result.computeIfAbsent(r.studyHallId(), k -> new LinkedHashSet<>());
            if (r.floorIds() == null || r.floorIds().isEmpty()) {
                floors.clear();
                floors.add(null); // marker: whole hall
                continue;
            }
            if (floors.contains(null)) {
                continue; // already the whole hall
            }
            for (Long floorId : r.floorIds()) {
                floorRepository.findByIdAndStudyHallId(floorId, r.studyHallId())
                        .orElseThrow(() -> new ResourceNotFoundException("Floor " + floorId + " in study hall " + r.studyHallId()));
                floors.add(floorId);
            }
        }
        return result;
    }

    private static void apply(Incharge incharge, Map<Long, Set<Long>> assignments) {
        incharge.getAssignments().clear();
        assignments.forEach((hallId, floors) -> {
            if (floors.contains(null)) {
                incharge.getAssignments().add(InchargeAssignment.of(incharge, hallId, null));
            } else {
                floors.forEach(f -> incharge.getAssignments().add(InchargeAssignment.of(incharge, hallId, f)));
            }
        });
    }

    private InchargeResponse toResponse(Incharge incharge) {
        Set<Long> hallIds = incharge.getAssignments().stream().map(InchargeAssignment::getStudyHallId).collect(Collectors.toSet());
        Map<Long, StudyHall> halls = studyHallRepository.findAllById(hallIds).stream()
                .collect(Collectors.toMap(StudyHall::getId, Function.identity()));
        Map<Long, List<InchargeAssignment>> byHall = new LinkedHashMap<>();
        incharge.getAssignments().stream()
                .sorted(Comparator.comparing(InchargeAssignment::getStudyHallId))
                .forEach(a -> byHall.computeIfAbsent(a.getStudyHallId(), k -> new ArrayList<>()).add(a));
        Map<Long, Floor> floorCache = new HashMap<>();
        List<AssignmentResponse> out = new ArrayList<>();
        byHall.forEach((hallId, list) -> {
            boolean whole = list.stream().anyMatch(a -> a.getFloorId() == null);
            List<FloorRef> floors = whole ? List.of() : list.stream()
                    .map(a -> floorCache.computeIfAbsent(a.getFloorId(), fid -> floorRepository.findById(fid).orElse(null)))
                    .filter(java.util.Objects::nonNull)
                    .map(f -> new FloorRef(f.getId(), f.getName(), f.getFloorNumber()))
                    .toList();
            StudyHall hall = halls.get(hallId);
            out.add(new AssignmentResponse(hallId, hall != null ? hall.getName() : null, whole, floors));
        });
        return new InchargeResponse(incharge.getId(), incharge.getAccountId(), incharge.getName(), incharge.getEmail(),
                incharge.getPhone(), incharge.getStatus(), out, incharge.getCreatedAt(), incharge.getUpdatedAt());
    }

    private static void requireIdentifier(String email, String phone) {
        if (blankToNull(email) == null && blankToNull(phone) == null) {
            throw new BusinessRuleException("IDENTIFIER_REQUIRED", "Give the incharge an email address or a phone number to log in with");
        }
    }

    private static String blankToNull(String v) {
        return v == null || v.isBlank() ? null : v.trim();
    }
}
