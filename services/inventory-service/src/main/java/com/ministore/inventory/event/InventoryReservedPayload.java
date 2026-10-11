package com.ministore.inventory.event;

import java.time.Instant;
import java.util.UUID;

/** Per line, not per order — one event for each variant successfully held. */
public record InventoryReservedPayload(
    UUID orderId,
    UUID variantId,
    UUID warehouseId,
    int quantity,
    Instant reservedAt
) {
}
