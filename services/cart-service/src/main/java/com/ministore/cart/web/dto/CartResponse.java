package com.ministore.cart.web.dto;

import java.util.List;

/**
 * No money anywhere, by decision — Change Log v8.0. The cart stores variant_id
 * and quantity only, so a money total could only come from calling catalog, and
 * coupling the READ path to catalog is TASK-085's job with TASK-085's own
 * decision about how to degrade.
 *
 * `totalQuantity` and `lineCount` are what "totals recompute after each change"
 * means here.
 */
public record CartResponse(
    List<CartLineResponse> lines,

    /** Null for an empty cart: it has no currency and accepts anything. */
    String currency,

    int lineCount,
    int totalQuantity
) {

    public static CartResponse of(List<CartLineResponse> lines, String currency) {
        return new CartResponse(
            lines,
            currency,
            lines.size(),
            lines.stream().mapToInt(CartLineResponse::quantity).sum());
    }
}
