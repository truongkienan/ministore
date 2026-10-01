package com.ministore.catalog.web.dto;

import com.ministore.catalog.domain.ProductVariant;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;

public record VariantResponse(
    UUID id,
    String sku,
    String name,
    BigDecimal price,
    String currency,
    BigDecimal compareAtPrice,
    Map<String, Object> attributes,
    boolean isDefault
) {
    public static VariantResponse from(ProductVariant variant) {
        return new VariantResponse(
            variant.getId(),
            variant.getSku(),
            variant.getName(),
            variant.getPrice(),
            variant.getCurrency() == null ? null : variant.getCurrency().trim(),
            variant.getCompareAtPrice(),
            variant.getAttributes(),
            variant.isDefaultVariant());
    }
}
