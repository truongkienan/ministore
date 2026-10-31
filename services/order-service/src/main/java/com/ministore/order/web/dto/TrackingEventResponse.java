package com.ministore.order.web.dto;

import com.ministore.order.domain.OrderStatus;
import com.ministore.order.domain.OrderStatusHistory;
import com.ministore.order.domain.TrackingActor;

import java.time.Instant;

/**
 * One step of the tracking timeline, TASK-095.
 *
 * `fromStatus` is null on the first entry — nothing preceded PENDING — and the
 * client needs that to render the first step differently from the rest rather
 * than inventing a predecessor.
 *
 * `changedBy` is NOT the stored value. See TrackingActor: an internal user id
 * would tell a customer which employee touched their order.
 *
 * `reason` IS the stored value, and that is a deliberate choice with a
 * consequence. It is the only explanation a customer gets for a cancellation,
 * so suppressing it would leave a staff cancellation unexplained — worse for the
 * customer than the risk it avoids. The consequence is that whatever an internal
 * user types into TASK-096's dashboard reaches the customer, which TASK-096's
 * own description does not mention and its status line now records.
 *
 * No `id`. A history row's identifier is of no use to a client that can only
 * read the timeline in order.
 */
public record TrackingEventResponse(
    OrderStatus fromStatus,
    OrderStatus toStatus,
    String reason,
    TrackingActor changedBy,
    Instant occurredAt
) {

    public static TrackingEventResponse from(OrderStatusHistory entry) {
        return new TrackingEventResponse(
            entry.getFromStatus(),
            entry.getToStatus(),
            entry.getReason(),
            TrackingActor.from(entry.getChangedBy()),
            entry.getCreatedAt());
    }
}
