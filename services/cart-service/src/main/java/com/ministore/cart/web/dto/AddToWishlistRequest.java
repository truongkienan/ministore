package com.ministore.cart.web.dto;

import jakarta.validation.constraints.NotNull;

import java.util.UUID;

/**
 * No quantity, unlike AddItemRequest. A wishlist is a set: the variant is
 * either saved or it is not, and saving it twice is the same assertion.
 */
public record AddToWishlistRequest(

    @NotNull(message = "Variant id is required")
    UUID variantId
) {
}
