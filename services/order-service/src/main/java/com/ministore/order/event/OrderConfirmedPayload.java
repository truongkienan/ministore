package com.ministore.order.event;

import com.ministore.order.domain.Order;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * OrderConfirmed, exactly as kafka-events.md specifies it — TASK-097.
 *
 * "This payload exists so notification-service can render the confirmation email
 * with ZERO CALLBACKS. That is the whole point of self-contained events." So it
 * carries the customer's name and email and every line, rather than an order id
 * the consumer would have to call back about.
 *
 * NOTHING CONSUMES IT YET. notification-service does not exist until Phase 11,
 * and publishing an event with no consumer is a deliberate choice rather than an
 * oversight: the contract is already written in kafka-events.md, the outbox makes
 * the publish nearly free, and the alternative is confirming orders silently and
 * having Phase 11 re-derive this payload from scratch. A producer waiting for its
 * consumer is cheap; a consumer waiting for its producer blocks a phase.
 *
 * Money as decimal strings, as every price in this project travels.
 */
public record OrderConfirmedPayload(
    UUID orderId,
    String orderNumber,
    UUID customerId,
    String customerEmail,
    String customerName,
    List<OrderItemPayload> items,
    String totalAmount,
    String currency,
    Instant confirmedAt
) {

    /**
     * @param order must have been loaded with its items. The saga reads it under
     *              a pessimistic lock with a JOIN FETCH for exactly this call —
     *              open-in-view is false, so a lazy collection here throws.
     */
    public static OrderConfirmedPayload of(Order order) {
        return new OrderConfirmedPayload(
            order.getId(),
            order.getOrderNumber(),
            order.getCustomerId(),
            order.getCustomerEmail(),
            order.getCustomerName(),
            order.getItems().stream()
                .map(item -> new OrderItemPayload(
                    item.getVariantId(),
                    item.getSku(),
                    item.getProductName(),
                    item.getUnitCode(),
                    item.getUnitPrice().toPlainString(),
                    item.getQuantity(),
                    item.getLineTotal().toPlainString()))
                .toList(),
            order.getTotalAmount().toPlainString(),
            order.getCurrency(),
            Instant.now());
    }
}
