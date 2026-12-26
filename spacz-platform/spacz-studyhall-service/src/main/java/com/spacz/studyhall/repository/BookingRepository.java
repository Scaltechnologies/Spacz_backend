package com.spacz.studyhall.repository;

import com.spacz.studyhall.entity.Booking;
import com.spacz.studyhall.entity.BookingStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.Set;

public interface BookingRepository extends JpaRepository<Booking, Long>, JpaSpecificationExecutor<Booking> {

    /** Does any seat-occupying booking overlap [start, end] (inclusive)? */
    @Query("""
            select count(b) > 0 from Booking b
            where b.seat.id = :seatId
              and b.status in :statuses
              and b.startDate <= :endDate and b.endDate >= :startDate""")
    boolean existsOverlapping(@Param("seatId") Long seatId, @Param("startDate") LocalDate startDate,
                              @Param("endDate") LocalDate endDate, @Param("statuses") List<BookingStatus> statuses);

    /** Any confirmed booking or live hold on the seat that ends on or after the given day. */
    @Query("""
            select count(b) > 0 from Booking b
            where b.seat.id = :seatId and b.endDate >= :from
              and (b.status = com.spacz.studyhall.entity.BookingStatus.CONFIRMED
                   or (b.status = com.spacz.studyhall.entity.BookingStatus.PENDING
                       and (b.holdType = com.spacz.studyhall.entity.HoldType.ONLINE_PAYMENT or b.paymentCheckPending = true or b.holdExpiresAt > :now)))""")
    boolean existsUpcomingOnSeat(@Param("seatId") Long seatId, @Param("from") LocalDate from, @Param("now") Instant now);

    /** Does the user already have a confirmed booking or live hold in the same hall on any of these dates? */
    @Query("""
            select count(b) > 0 from Booking b
            where b.userId = :userId and b.studyHall.id = :hallId
              and b.startDate <= :endDate and b.endDate >= :startDate
              and (b.status = com.spacz.studyhall.entity.BookingStatus.CONFIRMED
                   or (b.status = com.spacz.studyhall.entity.BookingStatus.PENDING
                       and (b.holdType = com.spacz.studyhall.entity.HoldType.ONLINE_PAYMENT or b.paymentCheckPending = true or b.holdExpiresAt > :now)))""")
    boolean existsUserOverlap(@Param("userId") Long userId, @Param("hallId") Long studyHallId,
                              @Param("startDate") LocalDate startDate, @Param("endDate") LocalDate endDate,
                              @Param("now") Instant now);

    /** Same as {@link #existsUserOverlap}, ignoring the other seats of the given booking group. */
    @Query("""
            select count(b) > 0 from Booking b
            where b.userId = :userId and b.studyHall.id = :hallId
              and b.startDate <= :endDate and b.endDate >= :startDate
              and (b.groupReference is null or b.groupReference <> :groupReference)
              and (b.status = com.spacz.studyhall.entity.BookingStatus.CONFIRMED
                   or (b.status = com.spacz.studyhall.entity.BookingStatus.PENDING
                       and (b.holdType = com.spacz.studyhall.entity.HoldType.ONLINE_PAYMENT or b.paymentCheckPending = true or b.holdExpiresAt > :now)))""")
    boolean existsUserOverlapOutsideGroup(@Param("userId") Long userId, @Param("hallId") Long studyHallId,
                                          @Param("startDate") LocalDate startDate, @Param("endDate") LocalDate endDate,
                                          @Param("now") Instant now, @Param("groupReference") String groupReference);

    /** Every seat of a multi-seat booking, oldest (the group's primary booking) first. */
    @EntityGraph(attributePaths = {"studyHall", "seat", "program"})
    List<Booking> findByGroupReferenceOrderByIdAsc(String groupReference);

    /** PENDING holds on this seat whose hold time has passed (never one with an open online payment). */
    @Query("""
            select b.id from Booking b where b.seat.id = :seatId and b.status = :pending and b.holdExpiresAt <= :now
              and b.holdType <> com.spacz.studyhall.entity.HoldType.ONLINE_PAYMENT and b.paymentCheckPending = false""")
    List<Long> findStaleHoldIds(@Param("seatId") Long seatId, @Param("now") Instant now,
                                @Param("pending") BookingStatus pending);

    /** Expires one hold if it is still a stale PENDING hold. Returns 1 if this call changed it, else 0. */
    @Modifying(flushAutomatically = true)
    @Query("""
            update Booking b set b.status = :expired, b.updatedAt = :now, b.version = b.version + 1
            where b.id = :id and b.status = :pending and b.holdExpiresAt <= :now
              and b.holdType <> com.spacz.studyhall.entity.HoldType.ONLINE_PAYMENT and b.paymentCheckPending = false""")
    int expireIfStale(@Param("id") Long id, @Param("now") Instant now,
                      @Param("pending") BookingStatus pending, @Param("expired") BookingStatus expired);

    /** Seats in the hall occupied by a CONFIRMED booking or a live PENDING hold overlapping [start, end]. */
    @Query("""
            select distinct b.seat.id from Booking b
            where b.studyHall.id = :hallId
              and b.startDate <= :endDate and b.endDate >= :startDate
              and (b.status = com.spacz.studyhall.entity.BookingStatus.CONFIRMED
                   or (b.status = com.spacz.studyhall.entity.BookingStatus.PENDING
                       and (b.holdType = com.spacz.studyhall.entity.HoldType.ONLINE_PAYMENT or b.paymentCheckPending = true or b.holdExpiresAt > :now)))""")
    Set<Long> findOccupiedSeatIds(@Param("hallId") Long studyHallId, @Param("startDate") LocalDate startDate,
                                  @Param("endDate") LocalDate endDate, @Param("now") Instant now);

    @EntityGraph(attributePaths = {"studyHall", "seat", "program"})
    @Query("select b from Booking b where b.id = :id")
    Optional<Booking> findDetailed(@Param("id") Long id);

    /** Row-locks the booking (SELECT ... FOR UPDATE): membership transfers queue here. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select b from Booking b where b.id = :id")
    Optional<Booking> findByIdForUpdate(@Param("id") Long id);

    /** Does the user hold another confirmed booking in this hall that has not ended (other than {@code excludeId})? */
    @Query("""
            select b from Booking b
            where b.userId = :userId and b.studyHall.id = :hallId and b.id <> :excludeId
              and b.status = com.spacz.studyhall.entity.BookingStatus.CONFIRMED and b.endDate >= :today
            order by b.endDate desc""")
    List<Booking> findOtherActiveInHall(@Param("userId") Long userId, @Param("hallId") Long studyHallId,
                                        @Param("excludeId") Long excludeId, @Param("today") LocalDate today);

    @EntityGraph(attributePaths = {"studyHall", "seat", "program"})
    Page<Booking> findByUserId(Long userId, Pageable pageable);

    /** Used by first-booking-only offers. */
    boolean existsByUserIdAndStatusIn(Long userId, List<BookingStatus> statuses);

    @EntityGraph(attributePaths = {"studyHall", "seat", "program"})
    Page<Booking> findByUserIdAndStatus(Long userId, BookingStatus status, Pageable pageable);

    /** Lapsed checkout and Pay at Hall holds. A seat with an open online payment is never released by the clock. */
    @Query("""
            select b.id from Booking b where b.status = :status and b.holdExpiresAt <= :now
              and b.holdType <> com.spacz.studyhall.entity.HoldType.ONLINE_PAYMENT and b.paymentCheckPending = false order by b.id""")
    List<Long> findExpiredHoldIds(@Param("status") BookingStatus pending, @Param("now") Instant now, Pageable pageable);

    /**
     * Primary bookings of lapsed holds that had an online payment: the gateway must be asked once more before the
     * seat may be released (PaymentService#settleLapsedHold).
     */
    @Query("""
            select b.id from Booking b where b.status = com.spacz.studyhall.entity.BookingStatus.PENDING
              and b.paymentCheckPending = true and b.holdExpiresAt <= :now
              and b.holdType <> com.spacz.studyhall.entity.HoldType.ONLINE_PAYMENT
              and (b.groupReference is null
                   or b.id = (select min(g.id) from Booking g where g.groupReference = b.groupReference))
            order by b.id""")
    List<Long> findHoldsAwaitingPaymentCheck(@Param("now") Instant now, Pageable pageable);

    @Query("select b from Booking b where b.status = :status and b.endDate < :today")
    List<Booking> findFinished(@Param("status") BookingStatus confirmed, @Param("today") LocalDate today, Pageable pageable);

    Optional<Booking> findByLegacyBookingId(Long legacyBookingId);

    boolean existsBySeat_Block_Id(Long blockId);

    boolean existsBySeat_Id(Long seatId);

    boolean existsByStudyHallId(Long studyHallId);

    @Query("select count(b) > 0 from Booking b where b.studyHall.vendor.id = :vendorProfileId")
    boolean existsForVendor(@Param("vendorProfileId") Long vendorProfileId);

    long countByStatus(BookingStatus status);

    long countByCreatedAtGreaterThanEqualAndCreatedAtLessThan(Instant from, Instant to);

    @Query("""
            select count(b) from Booking b
            where b.status = com.spacz.studyhall.entity.BookingStatus.CONFIRMED
              and b.startDate <= :day and b.endDate >= :day""")
    long countConfirmedOn(@Param("day") LocalDate day);

    /** A vendor's paid bookings (CONFIRMED / COMPLETED) confirmed in [from, to), with hall and vendor. */
    @Query("""
            select b from Booking b join fetch b.studyHall h join fetch h.vendor v
            where v.vendorId = :vendorId and b.status in :statuses and b.confirmedAt >= :from and b.confirmedAt < :to""")
    List<Booking> findConfirmedForVendor(@org.springframework.data.repository.query.Param("vendorId") Long vendorId,
                                         @org.springframework.data.repository.query.Param("statuses") java.util.Collection<com.spacz.studyhall.entity.BookingStatus> statuses,
                                         @org.springframework.data.repository.query.Param("from") java.time.Instant from,
                                         @org.springframework.data.repository.query.Param("to") java.time.Instant to);
}
