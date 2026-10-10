package com.ministore.inventory.web.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.UUID;

/**
 * orderId is the reservation key. Paired with the movement type it forms
 * UNIQUE (reference_type, reference_id, type), which is what makes a replay a
 * no-op rather than a second reservation.
 */
public record MovementRequest(

    @NotNull(message = "Variant id is required")
    UUID variantId,

    @Min(value = 1, message = "Quantity must be at least 1")
    int quantity,

    @NotBlank(message = "Order id is required")
    @Size(max = 100, message = "Order id must be at most 100 characters")
    String orderId
) {
}
