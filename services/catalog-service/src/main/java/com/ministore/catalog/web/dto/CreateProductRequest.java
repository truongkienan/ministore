package com.ministore.catalog.web.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * @NotEmpty on variants enforces database-design.md's rule structurally: every
 * product has at least one variant, so cart, order and inventory code never
 * branches on whether variants exist. A simple grocery item gets one default.
 *
 * @Valid on the list is required — without it the constraints inside each
 * VariantRequest are never evaluated.
 */
public record CreateProductRequest(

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
    String unitCode,

    @NotEmpty(message = "A product needs at least one variant")
    @Valid
    List<VariantRequest> variants
) {
}
