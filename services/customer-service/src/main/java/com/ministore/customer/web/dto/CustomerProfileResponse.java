package com.ministore.customer.web.dto;

import com.ministore.customer.domain.Customer;
import com.ministore.customer.domain.Gender;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * A DTO rather than the entity, per the project's API rules. The entity would
 * also drag JPA's lifecycle into the response body.
 */
public record CustomerProfileResponse(
    UUID id,
    String email,
    String fullName,
    String phone,
    LocalDate dateOfBirth,
    Gender gender,
    String avatarUrl,
    Instant createdAt,
    Instant updatedAt
) {

    public static CustomerProfileResponse from(Customer customer) {
        return new CustomerProfileResponse(
            customer.getId(),
            customer.getEmail(),
            customer.getFullName(),
            customer.getPhone(),
            customer.getDateOfBirth(),
            customer.getGender(),
            customer.getAvatarUrl(),
            customer.getCreatedAt(),
            customer.getUpdatedAt());
    }
}
