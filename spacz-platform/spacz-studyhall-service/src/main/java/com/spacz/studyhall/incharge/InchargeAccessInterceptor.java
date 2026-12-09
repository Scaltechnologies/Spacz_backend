package com.spacz.studyhall.incharge;

import com.spacz.studyhall.exception.ForbiddenException;
import com.spacz.studyhall.repository.SeatRepository;
import com.spacz.studyhall.security.AuthenticatedUser;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Runs before every controller method of an INCHARGE request:
 * <ol>
 *   <li>re-reads the incharge on EVERY request, so deactivation, revocation and assignment changes made by the
 *       owner take effect immediately, whatever the (up to 15-minute) access token says;</li>
 *   <li>builds its {@link InchargeScope} for the services ({@link InchargeGuard});</li>
 *   <li>checks the study hall in the path, and that hall-level changes (details, hours, photos, amenities, exams,
 *       floors) come from an incharge of the whole hall.</li>
 * </ol>
 * Which routes an incharge may call at all is decided by {@code @PreAuthorize} (owner-only by default, e.g. every
 * revenue, transaction, wallet and withdrawal route); blocks, seats, bookings, enrollments and payments are
 * checked against the scope in their services.
 */
@Component
@RequiredArgsConstructor
public class InchargeAccessInterceptor implements HandlerInterceptor {

    /** Non-GET requests on these hall sub-resources change the hall itself. */
    private static final Pattern HALL_LEVEL_WRITE =
            Pattern.compile("^/api/studyhalls/[^/]+(/(operating-hours|images|amenities|programs|space-type|floors|status|submit)(/.*)?)?$");

    private final InchargeRepository inchargeRepository;
    private final SeatRepository seatRepository;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !(auth.getPrincipal() instanceof AuthenticatedUser user) || !user.isIncharge()) {
            return true;
        }
        Incharge incharge = inchargeRepository.findByAccountId(user.inchargeId())
                .filter(i -> Objects.equals(i.getVendorId(), user.userId()))
                .orElseThrow(() -> new ForbiddenException("INCHARGE_NOT_FOUND", "This incharge login no longer exists."));
        if (incharge.getStatus() != InchargeStatus.ACTIVE) {
            throw new ForbiddenException("INCHARGE_INACTIVE",
                    "Your incharge access has been " + (incharge.getStatus() == InchargeStatus.REVOKED ? "revoked" : "deactivated")
                            + " by the study hall owner.");
        }
        InchargeGuard.set(scopeOf(incharge));

        @SuppressWarnings("unchecked")
        Map<String, String> vars = (Map<String, String>) request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
        String path = request.getRequestURI().substring(request.getContextPath().length());
        if (vars != null && path.startsWith("/api/studyhalls/")) {
            Long hallId = parse(vars.getOrDefault("studyHallId", vars.get("id")));
            if (hallId != null) {
                InchargeGuard.requireHall(hallId);
                if (!"GET".equalsIgnoreCase(request.getMethod()) && HALL_LEVEL_WRITE.matcher(path).matches()) {
                    InchargeGuard.requireWholeHall(hallId);
                }
            }
        }
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        InchargeGuard.clear();
    }

    private InchargeScope scopeOf(Incharge incharge) {
        Set<Long> whole = new HashSet<>();
        Map<Long, Set<Long>> floors = new HashMap<>();
        for (InchargeAssignment a : incharge.getAssignments()) {
            if (a.getFloorId() == null) {
                whole.add(a.getStudyHallId());
            } else {
                floors.computeIfAbsent(a.getStudyHallId(), k -> new HashSet<>()).add(a.getFloorId());
            }
        }
        whole.forEach(floors::remove);
        Set<Long> floorIds = new HashSet<>();
        floors.values().forEach(floorIds::addAll);
        Set<Long> seatIds = floorIds.isEmpty() ? Set.of() : new HashSet<>(seatRepository.findIdsByFloorIds(floorIds));
        return new InchargeScope(incharge.getAccountId(), incharge.getVendorId(), whole, floors, seatIds);
    }

    private static Long parse(String value) {
        try {
            return value == null ? null : Long.valueOf(value);
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}
