package com.ministore.order.web.dto;

import com.ministore.order.domain.OrderStatus;
import com.ministore.order.domain.OrderStatusHistory;

import java.time.Instant;
import java.util.UUID;

/**
 * One step of the timeline as STAFF see it, TASK-096.
 *
 * The deliberate opposite of TASK-095's TrackingEventResponse in exactly two
 * places, and those two places are the whole point of Stage A:
 *
 *   internalNote  — present here, absent there. Nothing else in the system reads
 *                   order_status_history.internal_note. Without this record,
 *                   Stage A would have added a column with no reader.
 *   changedBy     — the RAW stored value here, coarsened to a TrackingActor
 *                   there. A dashboard user is answering "who did this", and
 *                   "STAFF" does not answer it; a customer must not learn which
 *                   employee touched their order.
 *
 * Keeping the two records side by side in one package is a risk worth naming:
 * someone could use this one in a customer-facing response and leak both fields
 * at once. The names are the guard — `Internal` is in the type name, and the
 * only thing that builds it is InternalOrderDetailResponse.
 *
 * `changedBy` is a String, not a UUID, because the column holds an internal user
 * id OR the literal SYSTEM OR the literal CUSTOMER. Resolving the id to a
 * username would mean a call into internal-identity-service per row; the
 * dashboard can do that lookup once per distinct actor if it wants a name.
 */
public record InternalStatusHistoryResponse(
    UUID id,
    OrderStatus fromStatus,
    OrderStatus toStatus,
    String reason,
    String internalNote,
    String changedBy,
    Instant occurredAt
) {

    public static InternalStatusHistoryResponse from(OrderStatusHistory entry) {
        return new InternalStatusHistoryResponse(
            entry.getId(),
            entry.getFromStatus(),
            entry.getToStatus(),
            entry.getReason(),
            entry.getInternalNote(),
            entry.getChangedBy(),
            entry.getCreatedAt());
    }
}
