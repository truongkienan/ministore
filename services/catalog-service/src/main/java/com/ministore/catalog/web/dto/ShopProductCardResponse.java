package com.ministore.catalog.web.dto;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.UUID;

/**
 * One tile on the shop page: image, name, price, struck-through was-price and the
 * discount badge the template renders as "30%".
 *
 * discountPercent is computed here rather than in the client so every client —
 * Angular now, anything later — rounds it the same way.
 */
public record ShopProductCardResponse(
    UUID id,
    String name,
    String slug,
    String unitCode,
    BigDecimal price,
    String currency,
    BigDecimal compareAtPrice,
    Integer discountPercent,
    String imageUrl,
    BigDecimal averageRating,
    int reviewCount
) {
    public static Integer discountOf(BigDecimal price, BigDecimal compareAt) {
        if (price == null || compareAt == null
            || compareAt.compareTo(price) <= 0 || compareAt.signum() == 0) {
            return null;
        }
        return compareAt.subtract(price)
            .multiply(BigDecimal.valueOf(100))
            .divide(compareAt, 0, RoundingMode.HALF_UP)
            .intValue();
    }
}
