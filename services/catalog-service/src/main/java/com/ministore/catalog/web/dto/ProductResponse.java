package com.ministore.catalog.web.dto;

import com.ministore.catalog.domain.Product;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** The full aggregate, returned by create, update and detail. */
public record ProductResponse(
    UUID id,
    String name,
    String slug,
    String description,
    String unitCode,
    String status,
    BigDecimal averageRating,
    int reviewCount,
    List<VariantResponse> variants,
    List<ImageResponse> images,
    Instant createdAt,
    Instant updatedAt
) {
    public static ProductResponse of(Product product,
                                     List<VariantResponse> variants,
                                     List<ImageResponse> images) {
        return new ProductResponse(
            product.getId(),
            product.getName(),
            product.getSlug(),
            product.getDescription(),
            product.getUnitCode(),
            product.getStatus().name(),
            product.getAverageRating(),
            product.getReviewCount(),
            variants,
            images,
            product.getCreatedAt(),
            product.getUpdatedAt());
    }
}
