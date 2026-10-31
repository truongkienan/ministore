package com.ministore.order.web.dto;

import com.ministore.order.domain.Order;
import com.ministore.order.domain.OrderStatus;
import com.ministore.order.domain.PaymentMethod;

import java.time.Instant;
import java.util.UUID;

/**
 * One row of the order-history list, TASK-094.
 *
 * NO LINES, which is why this exists rather than reusing OrderResponse. A
 * customer scanning their history wants dates, totals and statuses; including
 * the lines would mean fetching a collection alongside a page, and Hibernate
 * cannot paginate that in the database — it loads every matching row and
 * paginates in memory, warning HHH90003004 as it does.
 *
 * No item count either. The task does not ask for one, and an honest count
 * needs a second grouped query over the page's ids — an N+1 if taken from
 * order.getItems().size(), since the summary deliberately does not load them.
 * The detail endpoint has the lines when a customer opens an order.
 */
public record OrderSummaryResponse(
    UUID id,
    String orderNumber,
    OrderStatus status,
    PaymentMethod paymentMethod,
    String currency,
    String totalAmount,
    Instant placedAt
) {

    public static OrderSummaryResponse from(Order order) {
        return new OrderSummaryResponse(
            order.getId(),
            order.getOrderNumber(),
            order.getStatus(),
            order.getPaymentMethod(),
            order.getCurrency(),
            order.getTotalAmount().toPlainString(),
            order.getPlacedAt());
    }
}
