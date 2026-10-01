package com.ministore.catalog.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** Product fields only. Variants have their own endpoints; status has publish/unpublish. */
public record UpdateProductRequest(

    @NotBlank(message = "Name is required")
    @Size(max = 200, message = "Name must be at most 200 characters")
    String name,

    @NotBlank(message = "Slug is required")
    @Size(max = 220, message = "Slug must be at most 220 characters")
    @Pattern(regexp = "^[a-z0-9]+(-[a-z0-9]+)*$",
        message = "Slug must be lowercase letters and digits separated by single hyphens")
    String slug,

    String description,

    @NotBlank(message = "Unit code is required")
    @Size(max = 10, message = "Unit code must be at most 10 characters")
    String unitCode
) {
}
