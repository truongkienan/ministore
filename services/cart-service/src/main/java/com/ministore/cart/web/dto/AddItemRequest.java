package com.ministore.cart.web.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

import java.util.UUID;

/**
 * Quantity is the amount to ADD, not the resulting total — "add to cart" pressed
 * twice means two. @Min(1) rather than @Min(0): adding nothing is meaningless,
 * and removal has its own endpoint.
 */
public record AddItemRequest(

    @NotNull(message = "Variant id is required")
    UUID variantId,

    @Min(value = 1, message = "Quantity must be at least 1")
    int quantity
) {
}
