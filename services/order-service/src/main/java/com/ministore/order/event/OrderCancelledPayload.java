package com.ministore.order.event;

import com.ministore.order.domain.CancellationReason;
import com.ministore.order.domain.Order;

import java.time.Instant;
import java.util.UUID;

/**
 * OrderCancelled — TASK-098.
 *
 * NO `items` ARRAY, which is a deliberate departure from kafka-events.md and
 * needs its reasoning recorded rather than discovered.
 *
 * That document specifies `variantId` and `warehouseId` per line "so
 * inventory-service can release the reservation without looking anything up".
 * Its only consumer does the opposite on purpose — TASK-077's release path says
 * "the payload's items are not consulted. They say what was ordered, not what
 * was held — and the commonest cancellation in this system is one caused by a
 * reservation that failed, where nothing is held at all." It releases by order
 * id, which is strictly more correct: what was ordered and what is held can
 * differ, and only inventory knows which.
 *
 * So the field would have no reader. Worse, order-service cannot honestly fill
 * it: `warehouseId` is on neither `orders` nor `order_items`, and the only place
 * it exists here is `order_saga_steps.detail`, captured from inventory's own
 * event. Populating it would mean reading inventory's internals back out to tell
 * inventory something it already knows.
 *
 * If notification-service wants the lines for a cancellation email in Phase 11,
 * that is the point to add them — with a consumer that reads them.
 */
public record OrderCancelledPayload(
    UUID orderId,
    String orderNumber,
    UUID customerId,
    String customerEmail,
    CancellationReason reason,
    String cancelledBy,
    Instant cancelledAt
) {

    /**
     * @param cancelledBy CUSTOMER, SYSTEM, or an internal user id — the same
     *                    three values order_status_history.changed_by holds. NOT
     *                    coarsened through TrackingActor: this is an internal
     *                    topic, and a consumer deciding whether to email the
     *                    customer needs to know a person was involved.
     */
    public static OrderCancelledPayload of(Order order,
                                           CancellationReason reason,
                                           String cancelledBy) {
        return new OrderCancelledPayload(
            order.getId(),
            order.getOrderNumber(),
            order.getCustomerId(),
            order.getCustomerEmail(),
            reason,
            cancelledBy,
            Instant.now());
    }
}
