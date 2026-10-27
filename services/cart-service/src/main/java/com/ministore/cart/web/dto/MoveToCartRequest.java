package com.ministore.cart.web.dto;

import jakarta.validation.constraints.Min;

/**
 * Quantity defaults to 1 at the service, because a wishlist stores none — this
 * exists so a client can move three of something without a second call.
 *
 * @Min(1) matches AddItemRequest: moving zero is meaningless, and removal from
 * the wishlist has its own endpoint.
 */
public record MoveToCartRequest(

    @Min(value = 1, message = "Quantity must be at least 1")
    int quantity
) {

    /** A body-less POST means one. */
    public static MoveToCartRequest one() {
        return new MoveToCartRequest(1);
    }
}
