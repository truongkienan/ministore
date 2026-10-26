package com.ministore.cart.web.dto;

import java.util.List;
import java.util.UUID;

/**
 * TASK-085 adds money and availability to what TASK-084 returned.
 *
 * `unknownVariantIds` mirrors the proto's own missing_variant_ids rather than
 * stuffing null-filled lines into `lines`. database-design.md: "A cart can
 * legitimately hold a variant whose product was archived or whose variant no
 * longer exists; the caller needs to know which lines to drop." Dropping them
 * silently would make items vanish from a shopper's cart with no explanation.
 *
 * `availabilityKnown` is false when inventory could not be reached. The cart is
 * still served — a cart without stock warnings is complete and correct, and the
 * warning is advisory since stock is enforced at checkout. That asymmetry
 * against catalog, which fails the request outright, is the deliberate decision
 * recorded for this task.
 */
public record CartResponse(
    List<CartLineResponse> lines,

    /** In the cart, but catalog has no such variant. The client should offer to remove them. */
    List<UUID> unknownVariantIds,

    /** Null for an empty cart: it has no currency and accepts anything. */
    String currency,

    int lineCount,
    int totalQuantity,

    /** Sum of lineTotal across `lines`, as a decimal string. Excludes unknown variants. */
    String total,

    /** False when inventory was unreachable; every line's availability is then null. */
    boolean availabilityKnown
) {
}
