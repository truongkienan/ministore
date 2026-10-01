package com.ministore.catalog.web.dto;

import com.ministore.catalog.domain.ProductImage;

import java.util.UUID;

public record ImageResponse(
    UUID id,
    UUID variantId,
    String url,
    String altText,
    int displayOrder,
    boolean isPrimary
) {
    public static ImageResponse from(ProductImage image) {
        return new ImageResponse(
            image.getId(),
            image.getVariantId(),
            image.getUrl(),
            image.getAltText(),
            image.getDisplayOrder(),
            image.isPrimary());
    }
}
