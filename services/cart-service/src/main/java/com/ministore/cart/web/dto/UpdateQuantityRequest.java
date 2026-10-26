package com.ministore.cart.web.dto;

import jakarta.validation.constraints.Min;

/**
 * The resulting quantity, not a delta — this endpoint sets, add() adds.
 *
 * @Min(1) makes zero a 400 rather than a silent removal. DELETE already removes
 * a line, and a client that computes its way to zero and finds the line gone is
 * harder to reason about than one told the value is invalid.
 */
public record UpdateQuantityRequest(

    @Min(value = 1, message = "Quantity must be at least 1; use DELETE to remove a line")
    int quantity
) {
}
