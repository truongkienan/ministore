package com.ministore.order.client.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.UUID;

/**
 * One chosen variant and how many of it — the only two things checkout takes
 * from the cart.
 *
 * cart-service's line also carries unitPrice, lineTotal, productName, sku,
 * unitCode, images and availability. None of it is read. Price comes from
 * catalog at checkout because the order snapshots what the customer is actually
 * charged, and the cart deliberately stores no price at all (TASK-084's
 * never-price rule), so anything it reports is itself a catalog read one hop
 * further away.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record CartLine(
    UUID variantId,
    int quantity
) {
}
