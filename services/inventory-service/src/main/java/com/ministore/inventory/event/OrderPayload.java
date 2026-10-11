package com.ministore.inventory.event;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Matches kafka-events.md's OrderCreated. order-service is Phase 9, so this
 *  contract is written against the document rather than a running producer. */
public record OrderPayload(
    UUID orderId,
    String orderNumber,
    UUID customerId,
    String paymentMethod,
    String currency,
    String subtotalAmount,
    String shippingAmount,
    String discountAmount,
    String totalAmount,
    List<OrderItemPayload> items,
    Instant placedAt,
    String reason
) {
}
