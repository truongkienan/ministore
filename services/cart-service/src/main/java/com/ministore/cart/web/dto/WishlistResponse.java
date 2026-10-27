package com.ministore.cart.web.dto;

import java.util.List;
import java.util.UUID;

/**
 * TASK-087 exposes one implicit "My Wishlist" per customer, so `name` is
 * constant today — it is carried because the schema supports named lists and a
 * client that reads it will not need changing when they arrive.
 *
 * `unknownVariantIds` mirrors the cart's handling: a saved variant whose
 * product was deleted outright is surfaced rather than dropped, so the client
 * can offer to remove it instead of the entry vanishing unexplained.
 */
public record WishlistResponse(
    UUID wishlistId,
    String name,
    List<WishlistLineResponse> lines,
    List<UUID> unknownVariantIds,
    int itemCount
) {
}
