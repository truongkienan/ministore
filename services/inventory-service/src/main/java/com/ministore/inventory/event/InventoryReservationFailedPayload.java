package com.ministore.inventory.event;

import java.util.UUID;

/**
 * Names the offending line. order-service needs to know which item failed and by
 * how much, not merely that the order cannot proceed.
 */
public record InventoryReservationFailedPayload(
    UUID orderId,
    UUID variantId,
    int requested,
    int available,
    String reason
) {
}
