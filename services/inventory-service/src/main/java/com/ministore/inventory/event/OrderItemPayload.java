package com.ministore.inventory.event;

import java.util.UUID;

/**
 * One line of an order. Inventory needs only variantId and quantity; the rest is
 * snapshot data order-service carries for its own records, and is accepted
 * rather than rejected so a later field addition does not break this consumer.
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
