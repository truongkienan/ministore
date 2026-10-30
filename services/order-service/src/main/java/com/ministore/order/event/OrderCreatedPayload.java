package com.ministore.order.event;

import com.ministore.order.domain.Order;
import com.ministore.order.domain.OrderItem;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * OrderCreated, exactly as kafka-events.md specifies it.
 *
 * Consumed by inventory-service to reserve stock (TASK-076, already built),
 * payment-service to create the payment record, and — from TASK-092 — by
 * cart-service to clear the cart.
 *
 * The BARE payload, not an envelope. outbox_events.payload stores this JSON and
 * the relay wraps it in EventEnvelope at publish time with @JsonRawValue, which
 * is what stops the payload being double-encoded inside the envelope.
 *
 * No `reason` field. inventory's OrderPayload has one because it handles
 * OrderCancelled too; OrderCreated has no reason to carry, and omitting it
 * deserialises as null on their side.
 */
public record OrderCreatedPayload(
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
    Instant placedAt
) {

    /**
     * Built from the PERSISTED order, which is why the caller must flush first:
     * id comes from @UuidGenerator at persist and placedAt from @PrePersist, so
     * serialising a transient Order would put two nulls on the wire.
     */
    public static OrderCreatedPayload of(Order order) {
        return new OrderCreatedPayload(
            order.getId(),
            order.getOrderNumber(),
            order.getCustomerId(),
            order.getPaymentMethod().name(),
            order.getCurrency(),
            order.getSubtotalAmount().toPlainString(),
            order.getShippingAmount().toPlainString(),
            order.getDiscountAmount().toPlainString(),
            order.getTotalAmount().toPlainString(),
            order.getItems().stream().map(OrderCreatedPayload::line).toList(),
            order.getPlacedAt());
    }

    private static OrderItemPayload line(OrderItem item) {
        return new OrderItemPayload(
            item.getVariantId(),
            item.getSku(),
            item.getProductName(),
            item.getUnitCode(),
            item.getUnitPrice().toPlainString(),
            item.getQuantity(),
            item.getLineTotal().toPlainString());
    }
}
