package com.ministore.customer.web.dto;

import com.ministore.customer.domain.Gender;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Past;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;

/**
 * No id field. The id comes from the token, never the body — accepting one
 * would create a second, forgeable way to say who you are.
 *
 * No email either: it is the login identifier and belongs to
 * customer-auth-service.
 */
public record UpdateProfileRequest(

    @NotBlank(message = "Full name is required")
    @Size(max = 150, message = "Full name must be at most 150 characters")
    String fullName,

    // Vietnamese mobile numbers, optionally in +84 form. Nullable: a customer
    // who has not given a phone number should be able to save other changes.
    @Pattern(regexp = "^(\\+84|0)[0-9]{9}$|^$",
        message = "Phone must be a Vietnamese number, 0xxxxxxxxx or +84xxxxxxxxx")
    @Size(max = 20, message = "Phone must be at most 20 characters")
    String phone,

    @Past(message = "Date of birth must be in the past")
    LocalDate dateOfBirth,

    Gender gender,

    @Size(max = 500, message = "Avatar URL must be at most 500 characters")
    String avatarUrl
) {
}
