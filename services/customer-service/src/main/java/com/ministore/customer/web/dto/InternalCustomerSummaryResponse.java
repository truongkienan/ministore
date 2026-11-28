package com.ministore.customer.web.dto;

import com.ministore.customer.domain.Customer;
import com.ministore.customer.domain.Gender;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * One customer as the dashboard's staff listing sees them — TASK-205.
 *
 * ---------------------------------------------------------------------------
 * THIS CARRIES EVERY FIELD THE PROFILE DOES, AND THAT IS A DECISION.
 * ---------------------------------------------------------------------------
 * `customer:read` is seeded onto ORDER_MANAGER so staff can look a customer up,
 * and the task it exists for is answering "where is my parcel" — which needs the
 * name, the email and the phone. Withholding the phone would make the permission
 * useless for its stated purpose while still exposing the identifying fields,
 * which is the worst of both.
 *
 * `date_of_birth` AND `gender` ARE THE TWO WORTH PAUSING ON. Both are optional
 * profile fields a customer may set, and neither helps a support agent. They are
 * included because the listing is a record view and a half-populated one invites
 * a second endpoint; the mitigation is that the permission is narrow and every
 * read of it is attributable. If that trade is revisited, the reversal trigger is
 * a role that needs the contact details and must not see the demographics — at
 * which point this splits into a summary and a detail response rather than
 * growing a flag.
 *
 * NO ADDRESSES. `customer_addresses` is a separate aggregate with its own
 * endpoints, and a listing that joined them would fetch N address sets to render
 * a table that shows none of them. A staff address view is a different task.
 *
 * NOTHING HERE IS A CREDENTIAL. The `customers` table holds no password — that
 * lives in customer-auth-service's `customer_credentials`, a different service
 * and a different database — so there is no hash to leak and no lockout state to
 * expose. Worth stating, because "the customer record" sounds like it would.
 */
public record InternalCustomerSummaryResponse(
    UUID id,
    String email,
    String fullName,
    String phone,
    LocalDate dateOfBirth,
    Gender gender,

    /**
     * When the profile row was created by the Kafka consumer, NOT when the
     * account was registered.
     *
     * The distinction is real and small: `CustomerRegistered` arrives 1–2
     * seconds after registration (TASK-081), and `created_at` defaults to
     * `now()` at insert. So this is the profile's age, which is within seconds
     * of the account's and is not the same fact. The authoritative registration
     * time lives in customer-auth-service.
     */
    Instant createdAt,

    Instant updatedAt
) {

    public static InternalCustomerSummaryResponse from(Customer customer) {
        return new InternalCustomerSummaryResponse(
            customer.getId(),
            customer.getEmail(),
            customer.getFullName(),
            customer.getPhone(),
            customer.getDateOfBirth(),
            customer.getGender(),
            customer.getCreatedAt(),
            customer.getUpdatedAt());
    }
}
