package com.spacz.studyhall.incharge;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * What the calling incharge may reach in this request: whole halls, and single floors of other halls
 * (with the seat ids on those floors, so bookings / enrollments / payments can be checked by seat).
 *
 * @param wholeHalls   halls assigned in full
 * @param floorsByHall floor-only assignments: hall id -> assigned floor ids
 * @param floorSeatIds every seat on an assigned floor (of the floor-only halls)
 */
public record InchargeScope(Long inchargeId, Long ownerId, Set<Long> wholeHalls, Map<Long, Set<Long>> floorsByHall,
                            Set<Long> floorSeatIds) {

    public boolean hall(Long hallId) {
        return hallId != null && (wholeHalls.contains(hallId) || floorsByHall.containsKey(hallId));
    }

    public boolean wholeHall(Long hallId) {
        return hallId != null && wholeHalls.contains(hallId);
    }

    public boolean floor(Long hallId, Long floorId) {
        return wholeHall(hallId) || (floorId != null && floorsByHall.getOrDefault(hallId, Set.of()).contains(floorId));
    }

    public boolean seat(Long hallId, Long seatId) {
        return wholeHall(hallId) || (seatId != null && floorSeatIds.contains(seatId));
    }

    public Set<Long> hallIds() {
        Set<Long> all = new HashSet<>(wholeHalls);
        all.addAll(floorsByHall.keySet());
        return all;
    }
}
