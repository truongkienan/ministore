package com.ministore.inventory.service;

import java.util.UUID;

/**
 * Either every line was held, or one line explains why none were.
 *
 * failedVariantId is null on success. available is what the offending line
 * actually had, which is what InventoryReservationFailed must report.
 */
public record OrderReservationResult(
    boolean reserved,
    UUID failedVariantId,
    int requested,
    int available,
    String reason
) {
    public static OrderReservationResult success() {
        return new OrderReservationResult(true, null, 0, 0, null);
    }

    public static OrderReservationResult failed(UUID variantId, int requested,
                                                int available, String reason) {
        return new OrderReservationResult(false, variantId, requested, available, reason);
    }
}
