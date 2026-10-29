package com.ministore.order.client.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;
import java.util.UUID;

/**
 * What order-service reads from cart-service's GET /api/v1/cart.
 *
 * Deliberately a LOCAL record, not an import of cart-service's CartResponse.
 * Services do not share DTO classes here: that would make order-service
 * recompile when cart changes a field it does not read, and it would turn an
 * internal response shape into a published contract by accident. The gRPC
 * contracts in `contracts` are shared precisely because they ARE published; a
 * REST response between two services is not.
 *
 * A deliberate SUBSET. cart-service returns prices, names, SKUs, images and
 * availability, and order-service reads none of it — only what was chosen and
 * how many. Every other value on the order comes from catalog, authoritatively,
 * at checkout. That is not defensiveness, it is what makes tampering
 * structurally impossible: there is no field a client could alter that reaches
 * an amount, because no price travels this path at all.
 *
 * Unknown-field tolerance is load-bearing for that subsetting, so it is declared
 * here rather than left to Boot's default of FAIL_ON_UNKNOWN_PROPERTIES=false —
 * a configuration change elsewhere should not break this.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record CartSnapshot(

    List<CartLine> lines,

    /**
     * In the cart but unknown to catalog. Checkout must refuse rather than
     * silently drop them: an order missing a line the shopper saw is worse than
     * a clear rejection telling them to remove it.
     */
    List<UUID> unknownVariantIds,

    /** Null for an empty cart, which has no currency and accepts anything. */
    String currency
) {

    public boolean isEmpty() {
        return lines == null || lines.isEmpty();
    }

    public boolean hasUnknownVariants() {
        return unknownVariantIds != null && !unknownVariantIds.isEmpty();
    }
}
