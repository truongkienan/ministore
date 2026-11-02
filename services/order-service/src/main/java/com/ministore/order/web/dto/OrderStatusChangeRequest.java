package com.ministore.order.web.dto;

import com.ministore.order.domain.OrderStatus;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * A staff override of an order's status, TASK-096.
 *
 * TWO text fields, and which one a staff member types into decides who reads it.
 * That is Stage A's split arriving at the surface, and it is the reason the
 * dashboard form must label them — a single "notes" box is how a note about a
 * customer ends up on that customer's tracking page.
 *
 * The @Size limits are the COLUMN widths, not taste: reason is VARCHAR(255) and
 * internal_note is VARCHAR(500) in V1 and V3. Without these a 300-character
 * reason reaches PostgreSQL, fails there, and the staff member gets a 500 for
 * something they could have fixed — which is precisely what BadRequest is for.
 */
public record OrderStatusChangeRequest(

    @NotNull(message = "status is required")
    OrderStatus status,

    /**
     * CUSTOMER-FACING — published verbatim on the customer's tracking timeline
     * by TASK-095. Optional, because a routine PROCESSING → SHIPPED needs no
     * explanation; a cancellation does, and nothing here can enforce that.
     */
    @Size(max = 255, message = "reason must be at most 255 characters")
    String reason,

    /**
     * STAFF-ONLY — reaches audit_logs and the internal detail view, never a
     * customer-facing endpoint.
     */
    @Size(max = 500, message = "internalNote must be at most 500 characters")
    String internalNote
) {
}
