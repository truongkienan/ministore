package com.ministore.order.web.dto;

import com.ministore.order.domain.Order;
import com.ministore.order.domain.OrderStatus;
import com.ministore.order.domain.OrderStatusHistory;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The tracking page's payload, TASK-095.
 *
 * Carries the order's CURRENT status as well as the timeline, even though the
 * last timeline entry's toStatus is the same value. A client should not have to
 * read the last element of a list to answer "where is my order" — and if the
 * timeline were ever empty, deriving the status from it would give nothing.
 *
 * `orderNumber` is here because it is what a customer quotes to support. The
 * order id is the thing they have in a URL; the number is the thing they say out
 * loud.
 *
 * No amounts, no lines, no address. This is "where is my order", not a second
 * rendering of the detail endpoint — TASK-094 owns that, and duplicating it here
 * would mean two endpoints to keep in step.
 */
public record OrderTrackingResponse(
    UUID orderId,
    String orderNumber,
    OrderStatus currentStatus,
    Instant placedAt,
    List<TrackingEventResponse> timeline
) {

    /**
     * @param history oldest first, as findByOrderIdOrderByCreatedAtAsc returns
     *                it — the order is the index's, not a sort applied here
     */
    public static OrderTrackingResponse of(Order order, List<OrderStatusHistory> history) {
        return new OrderTrackingResponse(
            order.getId(),
            order.getOrderNumber(),
            order.getStatus(),
            order.getPlacedAt(),
            history.stream().map(TrackingEventResponse::from).toList());
    }
}
