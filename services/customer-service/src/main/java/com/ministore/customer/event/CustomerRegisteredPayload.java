package com.ministore.customer.event;

import java.time.Instant;
import java.util.UUID;

/**
 * The four fields kafka-events.md documents for CustomerRegistered, no more.
 *
 * registeredAt is read but not stored: the schema gives customers only
 * created_at, which is when the profile row appeared rather than when the
 * account was created. Normally those differ by milliseconds. They differed by
 * three weeks for the two events stranded by the missing relay, which is a good
 * reminder that "when did this customer join" is a question for the auth domain
 * and not for this table.
 */
public record CustomerRegisteredPayload(
    UUID customerId,
    String email,
    String fullName,
    Instant registeredAt
) {
}
