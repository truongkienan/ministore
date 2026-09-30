package com.ministore.catalog.web.dto;

import com.ministore.catalog.domain.Category;

import java.time.Instant;
import java.util.UUID;

/** Flat shape, returned by create and update. The tree listing uses CategoryTreeNode. */
public record CategoryResponse(
    UUID id,
    UUID parentId,
    String name,
    String slug,
    String description,
    int displayOrder,
    boolean active,
    Instant createdAt,
    Instant updatedAt
) {
    public static CategoryResponse from(Category category) {
        return new CategoryResponse(
            category.getId(),
            category.getParentId(),
            category.getName(),
            category.getSlug(),
            category.getDescription(),
            category.getDisplayOrder(),
            category.isActive(),
            category.getCreatedAt(),
            category.getUpdatedAt());
    }
}
