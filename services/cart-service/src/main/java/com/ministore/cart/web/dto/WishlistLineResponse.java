package com.ministore.cart.web.dto;

import java.time.Instant;
import java.util.UUID;

/**
 * One saved variant, enriched from catalog — TASK-087.
 *
 * No quantity: a wishlist records that something is wanted, not how much. The
 * quantity is chosen when it moves to the cart, where 1 is the default.
 *
 * Money is a decimal string at scale 4, same as the cart, because a JSON number
 * is a double in most clients and a double cannot represent money exactly.
 *
 * `purchasable` false means the product was archived after it was saved. The
 * line is still shown — a shopper should see what they saved and be told it is
 * unavailable, not have it silently disappear.
 */
public record WishlistLineResponse(
    UUID variantId,
    String productName,
    String variantName,
    String sku,
    String unitCode,
    String productSlug,
    String imageUrl,
    String imageAlt,
    String unitPrice,
    String currency,
    boolean purchasable,
    Instant savedAt
) {
}
