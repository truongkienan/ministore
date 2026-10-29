package com.ministore.order.service;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * One validated, priced order line — every field snapshotted from catalog at
 * this moment, which is what makes it safe to freeze onto order_items.
 *
 * Maps one-to-one onto that table's columns. Both ids are carried, for
 * analytics only and neither a foreign key: variantId identifies WHAT was
 * bought, since a product has many variants, and "product id" alone would be
 * ambiguous (Change Log v9.1).
 */
public record QuotedLine(
    UUID variantId,
    UUID productId,
    String sku,
    String productName,

    /** Nullable: a product with a single variant need not name it. */
    String variantName,

    String unitCode,
    BigDecimal unitPrice,
    int quantity,

    /**
     * unitPrice × quantity, computed here and frozen.
     * ck_order_items_line_total enforces exactly this equality in the database,
     * so a mismatch is a constraint violation rather than a silent wrong total.
     */
    BigDecimal lineTotal
) {
}
