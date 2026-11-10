package com.ministore.order.event;

import com.ministore.order.domain.Order;

import java.time.Instant;
import java.util.UUID;

/**
 * `OrderDelivered` on `order-events` — TASK-103.
 *
 * SPECIFIED SINCE TASK-008 AND NEVER IMPLEMENTED. kafka-events.md documents
 * this payload and `OrderShipped` alongside it; order-service published only
 * OrderCreated, OrderConfirmed and OrderCancelled. TASK-103 needs this one
 * because a COD payment is captured when delivery is confirmed, and
 * payment-service cannot learn that from anything currently on the topic:
 * `OrderStatusChanged` goes to `audit-events`, which is internal-identity's
 * audit trail, not an order lifecycle stream.
 *
 * `OrderShipped` REMAINS UNIMPLEMENTED, deliberately. Nothing consumes it yet
 * and TASK-103 does not need it; adding it here would be scope this task did
 * not ask for. It is still specified and still missing.
 *
 * Fields exactly as kafka-events.md gives them — including customerEmail, which
 * notification-service will need to tell the customer their order arrived, and
 * which is already snapshotted on the order so no cross-service call is
 * required to produce it.
 */
public record OrderDeliveredPayload(
    UUID orderId,
    String orderNumber,
    UUID customerId,
    String customerEmail,
    Instant deliveredAt
) {

    public static OrderDeliveredPayload of(Order order) {
        return new OrderDeliveredPayload(
            order.getId(),
            order.getOrderNumber(),
            order.getCustomerId(),
            order.getCustomerEmail(),
            Instant.now());
    }
}
