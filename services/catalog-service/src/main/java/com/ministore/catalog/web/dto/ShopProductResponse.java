package com.ministore.catalog.web.dto;

import com.ministore.catalog.domain.Product;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * The product-detail page. Deliberately not ProductResponse: that one carries
 * status, averageRating bookkeeping and admin-only shape. A storefront response
 * should expose what the page renders and nothing more.
 */
public record ShopProductResponse(
    UUID id,
    String name,
    String slug,
    String description,
    String unitCode,
    BigDecimal averageRating,
    int reviewCount,
    List<VariantResponse> variants,
    List<ImageResponse> images,
    List<CategoryRefResponse> categories
) {
    public static ShopProductResponse of(Product product,
                                         List<VariantResponse> variants,
                                         List<ImageResponse> images,
                                         List<CategoryRefResponse> categories) {
        return new ShopProductResponse(
            product.getId(),
            product.getName(),
            product.getSlug(),
            product.getDescription(),
            product.getUnitCode(),
            product.getAverageRating(),
            product.getReviewCount(),
            variants,
            images,
            categories);
    }
}
