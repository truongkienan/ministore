package com.ministore.customerauth.web.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record RegisterCustomerRequest(

    @NotBlank(message = "Email is required")
    @Email(message = "Email must be a valid address")
    @Size(max = 255, message = "Email must be at most 255 characters")
    String email,

    @NotBlank(message = "Password is required")
    // Minimum lives in CustomerRegistrationService — it is configurable, and an
    // annotation attribute must be a compile-time constant. The maximum stays
    // here: 128 is a bcrypt-era guard, not a policy, and never changes.
    @Size(max = 128, message = "Password must be at most 128 characters")
    String password,

    @NotBlank(message = "Full name is required")
    @Size(max = 150, message = "Full name must be at most 150 characters")
    String fullName
) {
}
