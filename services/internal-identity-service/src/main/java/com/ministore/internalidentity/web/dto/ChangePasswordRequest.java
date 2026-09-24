package com.ministore.internalidentity.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record ChangePasswordRequest(

    @NotBlank(message = "New password is required")
    @Size(min = 12, message = "New password must be at least 12 characters")
    String newPassword
) {
}
