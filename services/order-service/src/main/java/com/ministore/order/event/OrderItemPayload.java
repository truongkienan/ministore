package com.ministore.order.event;

import java.util.UUID;

/**
 * One line as it appears on the wire.
 *
 * THIS SHAPE IS ALREADY PINNED. inventory-service's OrderItemPayload has
 * deserialised it since TASK-076, so a renamed field here does not fail — it
 * arrives as null and inventory skips the line, reserving nothing, silently.
 * Compare against that record before changing anything.
 *
 * Money as decimal strings, as kafka-events.md specifies and every price in this
 * project travels: JSON has one numeric type and most clients parse it as a
 * double, which cannot represent 0.1 exactly.
 *
 * productId is absent, matching the documented payload. database-design.md keeps
 * it on order_items for analytics and says it is "never used to display an
 * order"; inventory reserves by variant.
 */
public record OrderItemPayload(
    UUID variantId,
    String sku,
    String productName,
    String unitCode,
    String unitPrice,
    int quantity,
    String lineTotal
) {
}
