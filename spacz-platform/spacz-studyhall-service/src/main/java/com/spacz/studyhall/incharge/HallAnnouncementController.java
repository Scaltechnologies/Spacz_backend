package com.spacz.studyhall.incharge;

import com.spacz.studyhall.config.OpenApiConfig;
import com.spacz.studyhall.entity.Booking;
import com.spacz.studyhall.entity.BookingStatus;
import com.spacz.studyhall.entity.Enrollment;
import com.spacz.studyhall.entity.EnrollmentStatus;
import com.spacz.studyhall.entity.StudyHall;
import com.spacz.studyhall.notify.NotificationEvent;
import com.spacz.studyhall.notify.Notifications;
import com.spacz.studyhall.repository.BookingRepository;
import com.spacz.studyhall.repository.BookingSpecifications;
import com.spacz.studyhall.repository.EnrollmentRepository;
import com.spacz.studyhall.repository.EnrollmentSpecifications;
import com.spacz.studyhall.security.AuthenticatedUser;
import com.spacz.studyhall.service.support.VendorAccess;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/**
 * The owner or an incharge sends an in-app + push message to the students of a study hall: everyone with an
 * active enrollment or a current/upcoming confirmed booking there. An incharge reaches only the students of its
 * assigned floors (or of the whole hall if assigned to it). Walk-ins without a SPACZ account get nothing.
 */
@RestController
@RequestMapping("/api/studyhalls/{studyHallId}/announcements")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('VENDOR', 'INCHARGE')")
@Tag(name = "Announcements", description = "Message the students of a study hall")
@SecurityRequirement(name = OpenApiConfig.BEARER)
public class HallAnnouncementController {

    private final VendorAccess vendorAccess;
    private final EnrollmentRepository enrollmentRepository;
    private final BookingRepository bookingRepository;
    private final Notifications notifications;
    private final Clock clock;

    public record AnnouncementRequest(@NotBlank @Size(max = 80) String title, @NotBlank @Size(max = 500) String message) {
    }

    public record AnnouncementResponse(int recipients) {
    }

    @PostMapping
    @Transactional(readOnly = true)
    @Operation(summary = "Notify the hall's current students", description = "Returns how many students were notified.")
    public AnnouncementResponse send(@AuthenticationPrincipal AuthenticatedUser caller, @PathVariable Long studyHallId,
                                     @Valid @RequestBody AnnouncementRequest request) {
        StudyHall hall = vendorAccess.writableHall(caller.userId(), studyHallId);
        LocalDate today = LocalDate.now(clock.withZone(ZoneId.of("Asia/Kolkata")));
        InchargeScope scope = InchargeGuard.current();

        Specification<Enrollment> enrollments = Specification.where(EnrollmentSpecifications.forHall(studyHallId))
                .and(EnrollmentSpecifications.withStatus(EnrollmentStatus.ACTIVE))
                .and(EnrollmentSpecifications.inInchargeScope(scope));
        Specification<Booking> bookings = Specification.where(BookingSpecifications.forHall(studyHallId))
                .and(BookingSpecifications.withStatus(BookingStatus.CONFIRMED))
                .and(BookingSpecifications.overlapping(today, null))
                .and(BookingSpecifications.inInchargeScope(scope));

        Set<Long> recipients = new LinkedHashSet<>();
        enrollmentRepository.findAll(enrollments).stream().map(Enrollment::getUserId).filter(Objects::nonNull).forEach(recipients::add);
        bookingRepository.findAll(bookings).stream().map(Booking::getUserId).filter(Objects::nonNull).forEach(recipients::add);

        String title = request.title().trim();
        String body = request.message().trim();
        for (Long userId : recipients) {
            notifications.send(NotificationEvent.toUser(userId, "USER", "ANNOUNCEMENT", "HALL_ANNOUNCEMENT",
                            hall.getName() + ": " + title, body)
                    .about("STUDY_HALL", hall.getId()).with("screen", "enrollments").with("studyHallId", hall.getId()));
        }
        return new AnnouncementResponse(recipients.size());
    }
}
