package com.ministore.order.event;

import com.ministore.order.domain.Order;

import java.time.Instant;
import java.util.UUID;

/**
 * `OrderShipped` on `order-events` — TASK-169.
 *
 * ---------------------------------------------------------------------------
 * TWO CONSUMERS WERE WAITING FOR AN EVENT NOBODY PUBLISHED.
 * ---------------------------------------------------------------------------
 * {@link OrderDeliveredPayload} said, correctly at TASK-103, that
 * "`OrderShipped` REMAINS UNIMPLEMENTED, deliberately. Nothing consumes it
 * yet". That stopped being true and nothing noticed:
 *
 *   * inventory-service's {@code OrderEventListener} branches
 *     {@code case "OrderShipped" -> ship(order)}, which closes the stock holds
 *     a shipped order is still holding.
 *   * notification-service's {@code DomainEventListener} maps it to
 *     {@code ORDER_SHIPPED} and lists a despatch notice among the types worth
 *     an email.
 *
 * MEASURED ON THE CONTAINERISED STACK, which is how it was found. A complete
 * purchase run to DELIVERED left the variant at
 * {@code quantity_on_hand=100, quantity_reserved=2}: the reservation was taken
 * at checkout and never closed, so the stock was never actually decremented.
 * order-service's outbox showed OrderCreated, OrderConfirmed, three
 * OrderStatusChanged and OrderDelivered — every one published — and
 * inventory-service logged "Ignoring OrderConfirmed" and "Ignoring
 * OrderDelivered", because the one event it was waiting for never came.
 *
 * WHY IT MATTERS BEYOND ONE WRONG NUMBER. `ck_inventories_reserved_within_stock`
 * requires reserved <= on_hand, so orphaned holds accumulate against a stock
 * figure that never falls — and once they meet it, every further order for that
 * variant is refused. The stock report is wrong long before anything breaks,
 * which is the worse half.
 *
 * A systematic check confirmed it is the only one of its kind: of the eight
 * event types any listener branches on, seven have a producer and this was the
 * eighth. {@code ProducedEventCoverageTest} in `common` now asserts that.
 *
 * The shape mirrors OrderDeliveredPayload deliberately. inventory reads only
 * orderId and orderNumber — {@code shipForOrder} closes holds by order — while
 * notification needs the customer and the address to send the despatch notice.
 */
public record OrderShippedPayload(
    UUID orderId,
    String orderNumber,
    UUID customerId,
    String customerEmail,
    Instant shippedAt
) {

    public static OrderShippedPayload of(Order order) {
        return new OrderShippedPayload(
            order.getId(),
            order.getOrderNumber(),
            order.getCustomerId(),
            order.getCustomerEmail(),
            Instant.now());
    }
}
