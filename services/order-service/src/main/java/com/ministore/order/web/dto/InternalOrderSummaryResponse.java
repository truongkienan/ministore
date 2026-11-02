package com.ministore.order.web.dto;

import com.ministore.order.domain.Order;
import com.ministore.order.domain.OrderStatus;
import com.ministore.order.domain.PaymentMethod;

import java.time.Instant;
import java.util.UUID;

/**
 * One row of the dashboard's order list, TASK-096.
 *
 * Exists rather than reusing OrderSummaryResponse because of three fields:
 * customerId, customerEmail and customerName. A customer scanning their own
 * history already knows whose orders they are, so TASK-094 left them out; a
 * staff member looking at orders ACROSS customers cannot use a list that does
 * not say who each one belongs to.
 *
 * That difference is the reason this is a separate record and not a flag on the
 * existing one. A `boolean includeCustomer` would put the decision at every call
 * site, and the one call site that got it wrong would leak one customer's
 * identity into another's history page.
 *
 * Still NO LINES, for the same reason as the customer summary: fetching a
 * collection alongside a page makes Hibernate paginate in memory (HHH90003004).
 */
public record InternalOrderSummaryResponse(
    UUID id,
    String orderNumber,
    UUID customerId,
    String customerEmail,
    String customerName,
    OrderStatus status,
    PaymentMethod paymentMethod,
    String currency,
    String totalAmount,
    Instant placedAt
) {

    public static InternalOrderSummaryResponse from(Order order) {
        return new InternalOrderSummaryResponse(
            order.getId(),
            order.getOrderNumber(),
            order.getCustomerId(),
            order.getCustomerEmail(),
            order.getCustomerName(),
            order.getStatus(),
            order.getPaymentMethod(),
            order.getCurrency(),
            order.getTotalAmount().toPlainString(),
            order.getPlacedAt());
    }
}
