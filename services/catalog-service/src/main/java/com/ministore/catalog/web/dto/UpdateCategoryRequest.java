package com.ministore.catalog.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.util.UUID;

/**
 * PUT semantics — this replaces the category wholesale. Every field is written,
 * so omitting active sends false and omitting parentId moves the category to the
 * root. A partial edit would be PATCH, which no task asks for.
 */
public record UpdateCategoryRequest(

    @NotBlank(message = "Name is required")
    @Size(max = 100, message = "Name must be at most 100 characters")
    String name,

    @NotBlank(message = "Slug is required")
    @Size(max = 120, message = "Slug must be at most 120 characters")
    @Pattern(regexp = "^[a-z0-9]+(-[a-z0-9]+)*$",
        message = "Slug must be lowercase letters and digits separated by single hyphens")
    String slug,

    @Size(max = 2000, message = "Description must be at most 2000 characters")
    String description,

    UUID parentId,

    @PositiveOrZero(message = "Display order must be zero or greater")
    int displayOrder,

    boolean active
) {
}
