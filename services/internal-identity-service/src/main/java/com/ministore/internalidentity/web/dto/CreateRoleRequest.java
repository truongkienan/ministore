package com.ministore.internalidentity.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record CreateRoleRequest(

    @NotBlank(message = "Name is required")
    @Size(max = 50, message = "Name must be at most 50 characters")
    @Pattern(regexp = "^[A-Z][A-Z0-9_]*$",
        message = "Name must be uppercase letters, digits and underscores, starting with a letter")
    String name,

    @Size(max = 255, message = "Description must be at most 255 characters")
    String description
) {
}
