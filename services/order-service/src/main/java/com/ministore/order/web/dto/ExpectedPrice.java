package com.ministore.order.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.util.UUID;

/**
 * What the client believes one line costs, echoed back from the cart it just
 * displayed.
 *
 * THIS IS NOT TRUSTED AS A PRICE. It is compared against catalog's authoritative
 * value and never used in any calculation. If it disagrees, checkout is refused
 * with PRICE_CHANGED and the client re-renders; it can never make the order
 * cheaper, because the amounts on the order are computed only from what catalog
 * returned.
 *
 * Why the client has to send it at all: detecting staleness requires knowing
 * what the customer SAW, and nothing server-side remembers that. The cart
 * deliberately stores no price — TASK-084's never-price rule, so a cart can
 * never display a stale one — which means a purely server-side comparison would
 * read both numbers from the same catalog call in the same moment and always
 * agree. Staleness would be undetectable.
 *
 * Per line rather than one expected total, because a total can match while the
 * composition has changed: one line up and another down by the same amount
 * leaves the sum identical and still charges the customer for something they
 * never agreed to.
 */
public record ExpectedPrice(

    @NotNull(message = "variantId is required")
    UUID variantId,

    /**
     * A decimal string, as the cart and the proto both carry prices. NOT a
     * double: a binary float cannot represent 0.1, and this value is compared
     * for equality against money.
     */
    @NotBlank(message = "unitPrice is required")
    String unitPrice
) {
}
