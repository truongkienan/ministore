package com.ministore.internalidentity.web.dto;

import jakarta.validation.constraints.NotBlank;

public record InternalLoginRequest(

    @NotBlank(message = "Username is required")
    String username,

    @NotBlank(message = "Password is required")
    String password
) {
}
