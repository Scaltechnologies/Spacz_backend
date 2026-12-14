package com.spacz.studyhall.transfer;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface BookingTransferRepository extends JpaRepository<BookingTransfer, Long>,
        JpaSpecificationExecutor<BookingTransfer> {

    /** With the booking, its hall and seat, for building views. */
    @EntityGraph(attributePaths = {"booking", "booking.studyHall", "booking.seat"})
    @Query("select t from BookingTransfer t where t.id = :id")
    Optional<BookingTransfer> findDetailed(@Param("id") Long id);

    /** Row-locks the request (taken after the booking's lock, always in that order). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from BookingTransfer t where t.id = :id")
    Optional<BookingTransfer> findByIdForUpdate(@Param("id") Long id);

    boolean existsByBookingIdAndStatus(Long bookingId, TransferStatus status);

    Optional<BookingTransfer> findFirstByBookingIdAndStatus(Long bookingId, TransferStatus status);

    /** Every request on a booking, oldest first (the APPROVED ones are the ownership chain). */
    @EntityGraph(attributePaths = {"booking", "booking.studyHall", "booking.seat"})
    List<BookingTransfer> findByBookingIdOrderByRequestedAtAscIdAsc(Long bookingId);

    /** The requests a student made on one booking, newest first. */
    @EntityGraph(attributePaths = {"booking", "booking.studyHall", "booking.seat"})
    List<BookingTransfer> findByBookingIdAndOriginalUserIdOrderByRequestedAtDescIdDesc(Long bookingId, Long originalUserId);

    /** The approved transfer that gave the booking to this student (latest one, if it came back to them). */
    Optional<BookingTransfer> findFirstByBookingIdAndRecipientUserIdAndStatusOrderByReviewedAtDescIdDesc(
            Long bookingId, Long recipientUserId, TransferStatus status);

    @EntityGraph(attributePaths = {"booking", "booking.studyHall", "booking.seat"})
    Page<BookingTransfer> findByOriginalUserId(Long originalUserId, Pageable pageable);

    /** Requests on several bookings (a page of the vendor's bookings), for transfer badges and chains. */
    @Query("select t from BookingTransfer t where t.booking.id in :bookingIds and t.status in :statuses "
            + "order by t.requestedAt asc, t.id asc")
    List<BookingTransfer> findForBookings(@Param("bookingIds") Collection<Long> bookingIds,
                                          @Param("statuses") Collection<TransferStatus> statuses);
}
