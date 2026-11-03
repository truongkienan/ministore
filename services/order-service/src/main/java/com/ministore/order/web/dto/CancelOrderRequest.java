package com.ministore.order.web.dto;

import jakarta.validation.constraints.Size;

/**
 * What a customer may say when cancelling — TASK-098.
 *
 * One optional field, and nothing else. No status (there is only one target), no
 * order id (it is in the path), no reason CODE — the code is CUSTOMER_REQUESTED
 * by construction, because this endpoint is the only thing that produces it. A
 * client that could name the code could claim its own order failed payment.
 *
 * @Size is the COLUMN width: order_status_history.reason is VARCHAR(255).
 * Without it a longer reason reaches PostgreSQL, fails there, and the customer
 * gets a 500 for something they could have shortened.
 */
public record CancelOrderRequest(

    @Size(max = 255, message = "reason must be at most 255 characters")
    String reason
) {
}
