package com.spacz.studyhall.controller;

import com.spacz.studyhall.config.OpenApiConfig;
import com.spacz.studyhall.dto.seat.BlockLayoutResponse;
import com.spacz.studyhall.dto.seat.BlockResponse;
import com.spacz.studyhall.dto.seat.CreateBlockRequest;
import com.spacz.studyhall.dto.seat.CreateSeatRequest;
import com.spacz.studyhall.dto.seat.FloorRequest;
import com.spacz.studyhall.dto.seat.FloorResponse;
import com.spacz.studyhall.dto.seat.HallLayoutResponse;
import com.spacz.studyhall.dto.seat.SeatMapResponse;
import com.spacz.studyhall.dto.seat.SeatResponse;
import com.spacz.studyhall.dto.seat.UpdateBlockRequest;
import com.spacz.studyhall.dto.seat.UpdateLayoutRequest;
import com.spacz.studyhall.dto.seat.UpdateSeatRequest;
import com.spacz.studyhall.security.AuthenticatedUser;
import com.spacz.studyhall.dto.seat.SeatingBatchRequest;
import com.spacz.studyhall.dto.seat.SeatingBatchResponse;
import com.spacz.studyhall.service.SeatingService;
import com.spacz.studyhall.service.impl.SeatingBatchService;
import com.spacz.studyhall.service.StudyHallQueryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;

@RestController
@RequestMapping("/api/studyhalls/{studyHallId}")
@RequiredArgsConstructor
@Tag(name = "Seating", description = "Floors, blocks with their physical layouts (seats, walkways, entrances ...) and seats")
@ApiErrorResponses
public class SeatingController {

    private final SeatingService seatingService;
    private final SeatingBatchService seatingBatchService;
    private final StudyHallQueryService queryService;

    @GetMapping("/seats")
    @Operation(summary = "Seat map with per-seat availability for a date range (defaults to today)",
            description = "Public for live halls; the owner sees it in any status.")
    public SeatMapResponse seats(@AuthenticationPrincipal AuthenticatedUser caller, @PathVariable Long studyHallId,
                                 @Parameter(example = "2026-10-01") @RequestParam(required = false)
                                 @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
                                 @Parameter(example = "2026-10-31") @RequestParam(required = false)
                                 @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate) {
        return queryService.seatMap(studyHallId, caller, startDate, endDate);
    }

    @GetMapping("/layout")
    @Operation(summary = "Physical layout: floors → blocks → grid cells (seats, walkways, entrances ...) "
            + "with per-seat availability for a date range (defaults to today)",
            description = "Every position of each block grid is listed row by row; positions without a seat or "
                    + "feature are EMPTY. Public for live halls; the owner sees it in any status.")
    public HallLayoutResponse layout(@AuthenticationPrincipal AuthenticatedUser caller, @PathVariable Long studyHallId,
                                     @Parameter(example = "2026-10-01") @RequestParam(required = false)
                                     @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
                                     @Parameter(example = "2026-10-31") @RequestParam(required = false)
                                     @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate) {
        return queryService.layout(studyHallId, caller, startDate, endDate);
    }

    @GetMapping("/floors")
    @PreAuthorize("hasAnyRole('VENDOR', 'INCHARGE')")
    @Operation(summary = "Floors of the hall", security = @SecurityRequirement(name = OpenApiConfig.BEARER))
    public List<FloorResponse> floors(@AuthenticationPrincipal AuthenticatedUser vendor, @PathVariable Long studyHallId) {
        return seatingService.listFloors(vendor.userId(), studyHallId);
    }

    @PostMapping("/floors")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAnyRole('VENDOR', 'INCHARGE')")
    @Operation(summary = "Add a floor", security = @SecurityRequirement(name = OpenApiConfig.BEARER))
    public FloorResponse createFloor(@AuthenticationPrincipal AuthenticatedUser vendor, @PathVariable Long studyHallId,
                                     @Valid @RequestBody FloorRequest request) {
        return seatingService.createFloor(vendor.userId(), studyHallId, request);
    }

    @PutMapping("/floors/{floorId}")
    @PreAuthorize("hasAnyRole('VENDOR', 'INCHARGE')")
    @Operation(summary = "Update a floor", security = @SecurityRequirement(name = OpenApiConfig.BEARER))
    public FloorResponse updateFloor(@AuthenticationPrincipal AuthenticatedUser vendor, @PathVariable Long studyHallId,
                                     @PathVariable Long floorId, @Valid @RequestBody FloorRequest request) {
        return seatingService.updateFloor(vendor.userId(), studyHallId, floorId, request);
    }

    @DeleteMapping("/floors/{floorId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAnyRole('VENDOR', 'INCHARGE')")
    @Operation(summary = "Delete a floor without blocks", security = @SecurityRequirement(name = OpenApiConfig.BEARER))
    public void deleteFloor(@AuthenticationPrincipal AuthenticatedUser vendor, @PathVariable Long studyHallId,
                            @PathVariable Long floorId) {
        seatingService.deleteFloor(vendor.userId(), studyHallId, floorId);
    }

    @PostMapping("/layout/batch")
    @PreAuthorize("hasAnyRole('VENDOR', 'INCHARGE')")
    @Operation(summary = "Save a seating-plan edit atomically",
            description = "Floors, blocks, layouts and seats in one transaction: all operations apply or none do. "
                    + "Errors name the failing step.",
            security = @SecurityRequirement(name = OpenApiConfig.BEARER))
    public SeatingBatchResponse batch(@AuthenticationPrincipal AuthenticatedUser vendor, @PathVariable Long studyHallId,
                                      @Valid @RequestBody SeatingBatchRequest request) {
        return seatingBatchService.apply(vendor.userId(), studyHallId, request);
    }

    @PutMapping("/blocks/{blockId}/layout")
    @PreAuthorize("hasAnyRole('VENDOR', 'INCHARGE')")
    @Operation(summary = "Replace a block's walkways, entrances, tables ... (seat cells are kept)",
            description = "Seats are added, moved and removed with the seat endpoints.",
            security = @SecurityRequirement(name = OpenApiConfig.BEARER))
    public BlockLayoutResponse updateLayout(@AuthenticationPrincipal AuthenticatedUser vendor,
                                            @PathVariable Long studyHallId, @PathVariable Long blockId,
                                            @Valid @RequestBody UpdateLayoutRequest request) {
        return seatingService.updateLayout(vendor.userId(), studyHallId, blockId, request);
    }

    @PostMapping("/seats")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAnyRole('VENDOR', 'INCHARGE')")
    @Operation(summary = "Add a seat in an empty cell of a block", security = @SecurityRequirement(name = OpenApiConfig.BEARER))
    public SeatResponse createSeat(@AuthenticationPrincipal AuthenticatedUser vendor, @PathVariable Long studyHallId,
                                   @Valid @RequestBody CreateSeatRequest request) {
        return seatingService.createSeat(vendor.userId(), studyHallId, request);
    }

    @PutMapping("/seats/{seatId}")
    @PreAuthorize("hasAnyRole('VENDOR', 'INCHARGE')")
    @Operation(summary = "Update a seat (number, type, status, price overrides)",
            security = @SecurityRequirement(name = OpenApiConfig.BEARER))
    public SeatResponse updateSeat(@AuthenticationPrincipal AuthenticatedUser vendor, @PathVariable Long studyHallId,
                                   @PathVariable Long seatId, @Valid @RequestBody UpdateSeatRequest request) {
        return seatingService.updateSeat(vendor.userId(), studyHallId, seatId, request);
    }

    @DeleteMapping("/seats/{seatId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAnyRole('VENDOR', 'INCHARGE')")
    @Operation(summary = "Delete a seat that has never been booked", security = @SecurityRequirement(name = OpenApiConfig.BEARER))
    public void deleteSeat(@AuthenticationPrincipal AuthenticatedUser vendor, @PathVariable Long studyHallId,
                           @PathVariable Long seatId) {
        seatingService.deleteSeat(vendor.userId(), studyHallId, seatId);
    }

    @PostMapping("/blocks")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAnyRole('VENDOR', 'INCHARGE')")
    @Operation(summary = "Create a block and generate its seats",
            description = "Example: 5 rows × 10 columns with gaps [{row:1,column:5},{row:2,column:5}] for an aisle.",
            security = @SecurityRequirement(name = OpenApiConfig.BEARER))
    public BlockResponse createBlock(@AuthenticationPrincipal AuthenticatedUser vendor, @PathVariable Long studyHallId,
                                     @Valid @RequestBody CreateBlockRequest request) {
        return seatingService.createBlock(vendor.userId(), studyHallId, request);
    }

    @GetMapping("/blocks")
    @PreAuthorize("hasAnyRole('VENDOR', 'INCHARGE')")
    @Operation(summary = "All blocks with their seats", security = @SecurityRequirement(name = OpenApiConfig.BEARER))
    public List<BlockResponse> blocks(@AuthenticationPrincipal AuthenticatedUser vendor, @PathVariable Long studyHallId) {
        return seatingService.listBlocks(vendor.userId(), studyHallId);
    }

    @PutMapping("/blocks/{blockId}")
    @PreAuthorize("hasAnyRole('VENDOR', 'INCHARGE')")
    @Operation(summary = "Update a block (name, grid size, prices, amenities)",
            security = @SecurityRequirement(name = OpenApiConfig.BEARER))
    public BlockResponse updateBlock(@AuthenticationPrincipal AuthenticatedUser vendor, @PathVariable Long studyHallId,
                                     @PathVariable Long blockId, @Valid @RequestBody UpdateBlockRequest request) {
        return seatingService.updateBlock(vendor.userId(), studyHallId, blockId, request);
    }

    @DeleteMapping("/blocks/{blockId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAnyRole('VENDOR', 'INCHARGE')")
    @Operation(summary = "Delete a block that has never been booked", security = @SecurityRequirement(name = OpenApiConfig.BEARER))
    public void deleteBlock(@AuthenticationPrincipal AuthenticatedUser vendor, @PathVariable Long studyHallId,
                            @PathVariable Long blockId) {
        seatingService.deleteBlock(vendor.userId(), studyHallId, blockId);
    }
}
