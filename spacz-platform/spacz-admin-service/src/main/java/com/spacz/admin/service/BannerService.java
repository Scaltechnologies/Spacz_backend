package com.spacz.admin.service;

import com.spacz.admin.client.StudyHallServiceClient;
import com.spacz.admin.dto.BannerDtos.BannerRequest;
import com.spacz.admin.dto.BannerDtos.BannerResponse;
import com.spacz.admin.dto.BannerDtos.PublicBanner;
import com.spacz.admin.entity.AuditAction;
import com.spacz.admin.entity.Banner;
import com.spacz.admin.exception.BusinessRuleException;
import com.spacz.admin.exception.ForbiddenException;
import com.spacz.admin.exception.ResourceNotFoundException;
import com.spacz.admin.repository.BannerRepository;
import com.spacz.admin.security.AuthenticatedUser;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.List;

/** Banners: admins manage all of them; vendors submit banners for their own halls, which need admin approval. */
@Service
@RequiredArgsConstructor
public class BannerService {

    private static final String ENTITY = "BANNER";

    private final BannerRepository repository;
    private final AuditService auditService;
    private final StudyHallServiceClient studyHallClient;
    private final Clock clock;

    // ── Admin ───────────────────────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<BannerResponse> list(Banner.Status status) {
        Instant now = clock.instant();
        List<Banner> banners = status == null ? repository.findAllByOrderByDisplayOrderAscCreatedAtDesc()
                : repository.findByStatusOrderByDisplayOrderAscCreatedAtDesc(status);
        return banners.stream().map(b -> BannerResponse.from(b, now)).toList();
    }

    @Transactional
    public BannerResponse create(AuthenticatedUser admin, BannerRequest request) {
        Banner banner = Banner.byAdmin(admin.userId());
        apply(banner, request);
        banner = repository.save(banner);
        auditService.record(admin, AuditAction.BANNER_CREATED, ENTITY, banner.getId(), "Created banner " + banner.getTitle());
        return BannerResponse.from(banner, clock.instant());
    }

    @Transactional
    public BannerResponse update(AuthenticatedUser admin, Long id, BannerRequest request) {
        Banner banner = find(id);
        apply(banner, request);
        auditService.record(admin, AuditAction.BANNER_UPDATED, ENTITY, id, "Updated banner " + banner.getTitle());
        return BannerResponse.from(banner, clock.instant());
    }

    @Transactional
    public BannerResponse setActive(AuthenticatedUser admin, Long id, boolean active) {
        Banner banner = find(id);
        banner.setActive(active);
        auditService.record(admin, AuditAction.BANNER_UPDATED, ENTITY, id, (active ? "Enabled" : "Disabled") + " banner " + banner.getTitle());
        return BannerResponse.from(banner, clock.instant());
    }

    @Transactional
    public BannerResponse approve(AuthenticatedUser admin, Long id) {
        Banner banner = find(id);
        banner.setStatus(Banner.Status.APPROVED);
        banner.setRejectionReason(null);
        auditService.record(admin, AuditAction.BANNER_APPROVED, ENTITY, id, "Approved banner " + banner.getTitle());
        return BannerResponse.from(banner, clock.instant());
    }

    @Transactional
    public BannerResponse reject(AuthenticatedUser admin, Long id, String reason) {
        Banner banner = find(id);
        banner.setStatus(Banner.Status.REJECTED);
        banner.setRejectionReason(reason.trim());
        auditService.record(admin, AuditAction.BANNER_REJECTED, ENTITY, id, "Rejected banner " + banner.getTitle() + ": " + reason);
        return BannerResponse.from(banner, clock.instant());
    }

    /** Sets display_order to the position in {@code ids}; banners not listed keep their order after them. */
    @Transactional
    public List<BannerResponse> reorder(AuthenticatedUser admin, List<Long> ids) {
        for (int i = 0; i < ids.size(); i++) {
            find(ids.get(i)).setDisplayOrder(i);
        }
        auditService.record(admin, AuditAction.BANNER_UPDATED, ENTITY, null, "Reordered " + ids.size() + " banners");
        return list(null);
    }

    @Transactional
    public void delete(AuthenticatedUser admin, Long id) {
        Banner banner = find(id);
        repository.delete(banner);
        auditService.record(admin, AuditAction.BANNER_DELETED, ENTITY, id, "Deleted banner " + banner.getTitle());
    }

    // ── Vendor ──────────────────────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<BannerResponse> mine(Long vendorId) {
        Instant now = clock.instant();
        return repository.findBySubmittedByVendorIdOrderByCreatedAtDesc(vendorId).stream()
                .map(b -> BannerResponse.from(b, now)).toList();
    }

    @Transactional
    public BannerResponse submit(Long vendorId, BannerRequest request) {
        Banner banner = Banner.byVendor(vendorId);
        applyVendor(banner, vendorId, request);
        return BannerResponse.from(repository.save(banner), clock.instant());
    }

    @Transactional
    public BannerResponse updateMine(Long vendorId, Long id, BannerRequest request) {
        Banner banner = own(vendorId, id);
        applyVendor(banner, vendorId, request);
        // Any change goes back to the admin for approval.
        banner.setStatus(Banner.Status.PENDING);
        banner.setRejectionReason(null);
        return BannerResponse.from(banner, clock.instant());
    }

    @Transactional
    public void deleteMine(Long vendorId, Long id) {
        repository.delete(own(vendorId, id));
    }

    // ── Students ────────────────────────────────────────────────────────────────────────────────

    /** Live, approved banners: for everyone, plus (with studyHallId) the ones for that hall. */
    @Transactional(readOnly = true)
    public List<PublicBanner> live(Long studyHallId) {
        return repository.findLive(clock.instant()).stream()
                .filter(b -> b.getAudience() == Banner.Audience.ALL_USERS
                        || (studyHallId != null && b.getStudyHallIds().contains(studyHallId)))
                .map(PublicBanner::from).toList();
    }

    // ── helpers ─────────────────────────────────────────────────────────────────────────────────

    private void applyVendor(Banner banner, Long vendorId, BannerRequest request) {
        if (request.studyHallIds() == null || request.studyHallIds().isEmpty()) {
            throw new BusinessRuleException("STUDY_HALL_REQUIRED", "Choose at least one of your study halls");
        }
        for (Long hallId : request.studyHallIds()) {
            Long owner = studyHallClient.getStudyHall(hallId).vendorId();
            if (!vendorId.equals(owner)) {
                throw new ForbiddenException("NOT_YOUR_STUDY_HALL", "You can add banners only to your own study halls");
            }
        }
        apply(banner, request);
        // Vendors can only target their own (just checked) halls, whatever audience was sent.
        banner.setAudience(Banner.Audience.STUDY_HALLS);
        banner.getStudyHallIds().clear();
        banner.getStudyHallIds().addAll(request.studyHallIds());
    }

    private static void apply(Banner banner, BannerRequest request) {
        banner.setTitle(request.title().trim());
        banner.setDescription(request.description() == null || request.description().isBlank() ? null : request.description().trim());
        banner.setImageUrl(request.imageUrl().trim());
        Banner.Audience audience = request.audience() != null ? request.audience() : Banner.Audience.ALL_USERS;
        banner.setAudience(audience);
        banner.getStudyHallIds().clear();
        if (audience == Banner.Audience.STUDY_HALLS && request.studyHallIds() != null) {
            banner.getStudyHallIds().addAll(request.studyHallIds());
        }
        banner.setStartAt(request.startAt());
        banner.setEndAt(request.endAt());
        banner.setActive(request.active() == null || request.active());
        banner.setDisplayOrder(request.displayOrder() != null ? request.displayOrder() : 0);
    }

    private Banner find(Long id) {
        return repository.findById(id).orElseThrow(() -> new ResourceNotFoundException("Banner", id));
    }

    private Banner own(Long vendorId, Long id) {
        Banner banner = find(id);
        if (!vendorId.equals(banner.getSubmittedByVendorId())) {
            throw new ResourceNotFoundException("Banner", id);
        }
        return banner;
    }
}
