package com.ministore.inventory.web.dto;

import com.ministore.inventory.service.ReservationOutcome;

/**
 * ALREADY_APPLIED returns 200, not a conflict. A replay must leave the caller in
 * the same state as the first delivery — that is the whole point of making the
 * operation idempotent, and returning 409 would make a retrying consumer treat
 * success as failure.
 */
public record MovementResponse(String outcome, boolean applied) {

    public static MovementResponse from(ReservationOutcome outcome) {
        return new MovementResponse(outcome.name(),
            outcome == ReservationOutcome.APPLIED);
    }
}
