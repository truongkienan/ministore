package com.ministore.catalog.web.dto;

import com.ministore.catalog.domain.Product;

import java.util.UUID;

/** The dashboard's product table — no variants or images, so the list stays one query. */
public record ProductSummaryResponse(
    UUID id,
    String name,
    String slug,
    String unitCode,
    String status
) {
    public static ProductSummaryResponse from(Product product) {
        return new ProductSummaryResponse(
            product.getId(),
            product.getName(),
            product.getSlug(),
            product.getUnitCode(),
            product.getStatus().name());
    }
}
