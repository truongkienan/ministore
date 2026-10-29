package com.ministore.order.client.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.UUID;

/**
 * One of the caller's own addresses, from customer-service's
 * GET /api/v1/customers/me/addresses.
 *
 * A local subset for the same reason as CartSnapshot: `isDefault`, `createdAt`,
 * `updatedAt` and `provinceCode` are not snapshotted onto an order, so reading
 * them would only create a reason to recompile.
 *
 * The seven text fields map one-to-one onto the orders table's shipping_*
 * columns, and wardCode onto shipping_ward_code — which `orders` keeps nullable
 * and un-foreign-keyed for analytics only, because wards live in
 * address-service and Vietnam's 2025 reform already moved some between
 * provinces.
 *
 * Note what is NOT here: an address id on the order. `orders` references none,
 * because customer_addresses rows can be edited or deleted and a past order
 * must not change when they are. The id below is used only to match the
 * customer's choice against this list, then discarded.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record CustomerAddress(
    UUID id,
    String recipientName,
    String phone,
    String line1,
    Integer wardCode,
    String wardName,
    String provinceName,
    String countryName
) {
}
