package com.ministore.customer.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * One record for create and update: the fields are identical, and two records
 * differing in nothing would only invite them to drift apart.
 *
 * All three hierarchy codes are required even though the ward alone would
 * identify the others. The redundancy is the point — it lets the server detect
 * a client working from stale hierarchy data, which is not hypothetical here:
 * Vietnam's 2025 reform moved wards between provinces and abolished the
 * district tier entirely. Without the cross-check, a stale client would save an
 * address under a province the ward no longer belongs to, silently.
 *
 * No customerId and no address id: both come from the token and the path.
 * Accepting either in the body would create a second, forgeable way to say
 * whose address this is.
 *
 * No ward, province or country NAMES either. Those are the server's to resolve
 * from address-service — taking them from the client would let a caller store
 * "Ward 1, Hanoi" against a ward code in Da Nang.
 *
 * The codes stay Integer on the way IN while AddressResponse returns them as
 * canonical zero-padded strings — TASK-053. That asymmetry is deliberate, not
 * an oversight: Jackson coerces "00001" to 1, so a client may send either the
 * canonical form it was given or a bare number, and both validate. Making the
 * request a String would buy nothing and would mean rejecting "1" from a
 * client that had round-tripped its own data.
 */
public record AddressRequest(

    @NotBlank(message = "Recipient name is required")
    @Size(max = 150, message = "Recipient name must be at most 150 characters")
    String recipientName,

    @NotBlank(message = "Phone is required")
    @Pattern(regexp = "^(\\+84|0)[0-9]{9}$",
        message = "Phone must be a Vietnamese number, 0xxxxxxxxx or +84xxxxxxxxx")
    String phone,

    @NotBlank(message = "Street address is required")
    @Size(max = 255, message = "Street address must be at most 255 characters")
    String line1,

    @NotNull(message = "Ward code is required")
    Integer wardCode,

    @NotNull(message = "Province code is required")
    Integer provinceCode,

    @NotBlank(message = "Country code is required")
    @Size(min = 2, max = 2, message = "Country code must be exactly 2 characters")
    String countryCode,

    /**
     * Honoured on create and update, with two rules the service enforces: the
     * first address a customer saves becomes the default whatever this says,
     * and false on the current default is ignored rather than leaving the
     * customer with no default at all.
     */
    boolean isDefault
) {
}
