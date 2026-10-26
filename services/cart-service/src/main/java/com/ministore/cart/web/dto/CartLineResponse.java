package com.ministore.cart.web.dto;

import java.util.UUID;

/**
 * variantId, not productId — Change Log v8.0. A product has many variants, so a
 * line keyed by product could not say which was chosen.
 *
 * Name, image and price arrive in TASK-085 via gRPC enrichment.
 */
public record CartLineResponse(UUID variantId, int quantity) {
}
