package com.ministore.cart.web.dto;

import java.util.UUID;

/**
 * One cart line, enriched from catalog and inventory — TASK-085.
 *
 * Money is a STRING, not a JSON number. The proto quotes prices as decimal
 * strings and so do the Kafka payloads, for the same reason: a JSON number is a
 * double in most clients, and a double cannot represent money exactly. Scale 4
 * throughout, matching NUMERIC(19,4).
 *
 * `available` and `sufficient` are boxed and NULLABLE on purpose. Null means
 * "inventory could not be asked", which is not the same claim as "none in
 * stock" — asserting a fact we do not have would be worse than admitting we
 * lack it. A client must distinguish them.
 */
public record CartLineResponse(
    UUID variantId,
    int quantity,

    String productName,
    String variantName,
    String sku,
    String unitCode,
    String productSlug,

    /** Empty when the product has no image. The storefront shows a placeholder. */
    String imageUrl,
    String imageAlt,

    String unitPrice,
    String lineTotal,

    /** The product's status is ACTIVE. False means it can no longer be bought. */
    boolean purchasable,

    /** on_hand minus reserved, across warehouses. Null when inventory was unreachable. */
    Integer available,

    /** Whether `available` covers `quantity`. Null when inventory was unreachable. */
    Boolean sufficient
) {
}
