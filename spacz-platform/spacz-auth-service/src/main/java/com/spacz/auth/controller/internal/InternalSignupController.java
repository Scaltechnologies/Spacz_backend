package com.spacz.auth.controller.internal;

import com.spacz.auth.entity.UserAccount;
import com.spacz.auth.exception.BusinessRuleException;
import com.spacz.auth.security.Role;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** New accounts per day and role (admin analytics). Days are business days (Asia/Kolkata by default). */
@RestController
@RequestMapping("/internal/accounts")
@RequiredArgsConstructor
@Tag(name = "Internal - Accounts")
public class InternalSignupController {

    private final EntityManager entityManager;

    public record SignupDay(LocalDate date, long students, long vendors) {
    }

    public record SignupReport(LocalDate from, LocalDate to, long students, long vendors, List<SignupDay> days) {
    }

    @GetMapping("/signups")
    @Transactional(readOnly = true)
    @Operation(summary = "Student and vendor sign-ups per day in [from, to]")
    public SignupReport signups(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                @RequestParam(defaultValue = "Asia/Kolkata") String zone) {
        if (to.isBefore(from) || ChronoUnit.DAYS.between(from, to) > 366) {
            throw new BusinessRuleException("INVALID_DATE_RANGE", "Choose a range of at most a year, 'from' before 'to'");
        }
        ZoneId zoneId = ZoneId.of(zone);
        List<UserAccount> accounts = entityManager.createQuery(
                        "select a from UserAccount a where a.createdAt >= :start and a.createdAt < :end and a.role <> :admin",
                        UserAccount.class)
                .setParameter("start", from.atStartOfDay(zoneId).toInstant())
                .setParameter("end", to.plusDays(1).atStartOfDay(zoneId).toInstant())
                .setParameter("admin", Role.ADMIN)
                .getResultList();
        Map<LocalDate, long[]> byDay = new LinkedHashMap<>();
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            byDay.put(d, new long[2]);
        }
        long students = 0;
        long vendors = 0;
        for (UserAccount account : accounts) {
            long[] day = byDay.get(LocalDate.ofInstant(account.getCreatedAt(), zoneId));
            if (day == null) continue;
            if (account.getRole() == Role.USER) {
                day[0]++;
                students++;
            } else {
                day[1]++;
                vendors++;
            }
        }
        return new SignupReport(from, to, students, vendors,
                byDay.entrySet().stream().map(e -> new SignupDay(e.getKey(), e.getValue()[0], e.getValue()[1])).toList());
    }
}
