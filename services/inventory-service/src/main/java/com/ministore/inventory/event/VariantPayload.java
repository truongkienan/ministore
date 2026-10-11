package com.ministore.inventory.event;

import java.util.UUID;

/** The variant shape catalog publishes. price is a decimal string, not a number. */
public record VariantPayload(
    UUID variantId,
    String sku,
    String price,
    String currency,
    Boolean isDefault
) {
}
