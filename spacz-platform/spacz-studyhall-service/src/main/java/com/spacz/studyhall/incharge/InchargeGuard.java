package com.spacz.studyhall.incharge;

import com.spacz.studyhall.entity.Block;
import com.spacz.studyhall.entity.Booking;
import com.spacz.studyhall.entity.Enrollment;
import com.spacz.studyhall.entity.Seat;
import com.spacz.studyhall.exception.ForbiddenException;

/**
 * Incharge reach checks for the current request (set by {@link InchargeAccessInterceptor}). For owners,
 * students and admins there is no scope and every check passes, so services can call these unconditionally.
 */
public final class InchargeGuard {

    private static final ThreadLocal<InchargeScope> CURRENT = new ThreadLocal<>();

    private InchargeGuard() {
    }

    static void set(InchargeScope scope) {
        CURRENT.set(scope);
    }

    static void clear() {
        CURRENT.remove();
    }

    /** The calling incharge's scope, or null when the caller is not an incharge. */
    public static InchargeScope current() {
        return CURRENT.get();
    }

    public static boolean allowsHall(Long hallId) {
        InchargeScope s = CURRENT.get();
        return s == null || s.hall(hallId);
    }

    public static boolean allowsWholeHall(Long hallId) {
        InchargeScope s = CURRENT.get();
        return s == null || s.wholeHall(hallId);
    }

    public static boolean allowsFloor(Long hallId, Long floorId) {
        InchargeScope s = CURRENT.get();
        return s == null || s.floor(hallId, floorId);
    }

    public static boolean allowsSeat(Long hallId, Long seatId) {
        InchargeScope s = CURRENT.get();
        return s == null || s.seat(hallId, seatId);
    }

    public static boolean allowsSeat(Seat seat) {
        return seat != null && allowsFloor(seat.getStudyHall().getId(), seat.getBlock().getFloor().getId());
    }

    public static boolean allowsBlock(Block block) {
        return block != null && allowsFloor(block.getStudyHall().getId(), block.getFloor().getId());
    }

    public static boolean allowsBooking(Booking booking) {
        return CURRENT.get() == null || allowsSeat(booking.getSeat());
    }

    /** An enrollment with a seat follows the seat's floor; one without a seat needs the whole hall. */
    public static boolean allowsEnrollment(Enrollment e) {
        if (CURRENT.get() == null) {
            return true;
        }
        return e.getSeat() != null ? allowsSeat(e.getSeat()) : allowsWholeHall(e.getStudyHall().getId());
    }

    public static void requireHall(Long hallId) {
        if (!allowsHall(hallId)) {
            throw outside("this study hall");
        }
    }

    public static void requireWholeHall(Long hallId) {
        if (!allowsWholeHall(hallId)) {
            throw new ForbiddenException("INCHARGE_SCOPE",
                    "Only the owner or an incharge of the whole study hall can do this.");
        }
    }

    public static void requireFloor(Long hallId, Long floorId) {
        if (!allowsFloor(hallId, floorId)) {
            throw outside("this floor");
        }
    }

    public static void requireSeat(Seat seat) {
        if (!allowsSeat(seat)) {
            throw outside("this seat's floor");
        }
    }

    public static void requireBlock(Block block) {
        if (!allowsBlock(block)) {
            throw outside("this block's floor");
        }
    }

    private static ForbiddenException outside(String what) {
        return new ForbiddenException("INCHARGE_SCOPE", "You are not assigned to " + what + ". Ask the owner to update your assignment.");
    }
}
