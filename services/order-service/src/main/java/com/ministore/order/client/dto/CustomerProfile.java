package com.ministore.order.client.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.UUID;

/**
 * The caller's own profile, from customer-service's GET /api/v1/customers/me.
 *
 * Read for exactly two fields, which orders snapshots as customer_email and
 * customer_name — "an invoice must still read correctly after either changes".
 *
 * The access token already carries an `email` claim, so this call could have
 * been avoided for half of it. It is made anyway: the name is not in the token
 * at all, and a claim is only accurate as of token issue, so an email changed
 * ten minutes ago would be snapshotted stale onto a permanent financial record.
 * One call gives both fields, both current.
 *
 * phone is deliberately NOT read from here. orders.shipping_phone comes from the
 * chosen address, because the person receiving a parcel is not always the
 * account holder — which is why the schema has both shipping_recipient_name and
 * customer_name rather than one field.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record CustomerProfile(
    UUID id,
    String email,
    String fullName
) {
}
