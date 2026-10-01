package com.ministore.catalog.web.dto;

import com.ministore.catalog.domain.Category;

import java.util.UUID;

/** Just enough to render a breadcrumb or a link. No parent, no timestamps. */
public record CategoryRefResponse(UUID id, String name, String slug) {

    public static CategoryRefResponse from(Category category) {
        return new CategoryRefResponse(category.getId(), category.getName(), category.getSlug());
    }
}
