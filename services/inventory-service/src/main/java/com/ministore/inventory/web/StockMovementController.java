package com.ministore.inventory.web;

import com.ministore.common.exception.BadRequestException;
import com.ministore.common.exception.ResourceNotFoundException;
import com.ministore.inventory.service.ReservationOutcome;
import com.ministore.inventory.service.ReservationService;
import com.ministore.inventory.web.dto.MovementRequest;
import com.ministore.inventory.web.dto.MovementResponse;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * These exist for dashboard correction and for testing the movement rules
 * directly. The real reservation path is TASK-076's Kafka consumer, which calls
 * the same ReservationService — service-communication.md is explicit that a
 * synchronous reservation would couple order acceptance to this service's
 * uptime.
 */
@RestController
@RequestMapping("/api/v1/admin/stock/movements")
public class StockMovementController {

    private final ReservationService reservations;

    public StockMovementController(ReservationService reservations) {
        this.reservations = reservations;
    }

    @PostMapping("/reserve")
    @PreAuthorize("hasAuthority('inventory:update')")
    public ResponseEntity<MovementResponse> reserve(@Valid @RequestBody MovementRequest request) {
        return respond(reservations.reserve(
            request.variantId(), request.quantity(), request.orderId()));
    }

    @PostMapping("/confirm")
    @PreAuthorize("hasAuthority('inventory:update')")
    public ResponseEntity<MovementResponse> confirm(@Valid @RequestBody MovementRequest request) {
        return respond(reservations.confirm(
            request.variantId(), request.quantity(), request.orderId()));
    }

    @PostMapping("/release")
    @PreAuthorize("hasAuthority('inventory:update')")
    public ResponseEntity<MovementResponse> release(@Valid @RequestBody MovementRequest request) {
        return respond(reservations.release(
            request.variantId(), request.quantity(), request.orderId()));
    }

    private ResponseEntity<MovementResponse> respond(ReservationOutcome outcome) {
        return switch (outcome) {
            case APPLIED, ALREADY_APPLIED -> ResponseEntity.ok(MovementResponse.from(outcome));
            case INSUFFICIENT_STOCK -> throw new BadRequestException(
                "INSUFFICIENT_STOCK", "Not enough available stock for that movement.");
            case UNKNOWN_VARIANT -> throw new ResourceNotFoundException("Inventory", "variant");
        };
    }
}
