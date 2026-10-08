package com.ministore.catalog.event;

import com.ministore.catalog.domain.ProductVariant;
import java.math.RoundingMode;

import java.util.UUID;

/**
 * price is a String, not a BigDecimal, because kafka-events.md renders it as
 * "45000.0000" — a quoted decimal. A JSON number would invite a consumer to parse
 * it as a float and lose cents. toPlainString also avoids scientific notation.
 */
public record VariantPayload(
    UUID variantId,
    String sku,
    String price,
    String currency,
    boolean isDefault
) {
    public static VariantPayload from(ProductVariant variant) {
        return new VariantPayload(
            variant.getId(),
            variant.getSku(),
            // The column is NUMERIC(19,4), so scale 4 is what is actually stored.
            // Within a transaction the entity may still hold the request's value,
            // which Jackson parsed at scale 0 — normalising here means the event
            // always matches the stored price and the shape kafka-events.md defines.
            variant.getPrice().setScale(4, RoundingMode.HALF_UP).toPlainString(),
            variant.getCurrency() == null ? null : variant.getCurrency().trim(),
            variant.isDefaultVariant());
    }
}
