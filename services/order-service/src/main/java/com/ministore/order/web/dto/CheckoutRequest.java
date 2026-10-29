package com.ministore.order.web.dto;

import com.ministore.order.domain.PaymentMethod;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

import java.util.List;
import java.util.UUID;

/**
 * Everything checkout accepts from the client, TASK-091.
 *
 * Note how little that is. There is no customer id — it comes from the token
 * subject. There are no quantities or variant ids — they come from the cart. No
 * line totals, no subtotal, no total, no currency, no product names. Every
 * amount on the resulting order is computed from catalog's prices, so "compute
 * all totals server-side so a tampered client cannot change the price" is
 * satisfied by the SHAPE of this record as much as by any check: there is no
 * field here a client could alter to change what it is charged.
 *
 * What is left is genuinely the customer's to choose — which of their addresses
 * to ship to, and how to pay — plus the prices they were shown, which exist
 * only to be compared. See ExpectedPrice.
 */
public record CheckoutRequest(

    /**
     * One of the caller's own addresses. Validated by membership in
     * /api/v1/customers/me/addresses, not by a lookup — order-service never
     * asks about an address that is not already the caller's.
     */
    @NotNull(message = "addressId is required")
    UUID addressId,

    @NotNull(message = "paymentMethod is required")
    PaymentMethod paymentMethod,

    /**
     * The prices the client displayed, one per cart line. Required and
     * non-empty: an optional staleness check is a staleness check a client can
     * skip, and this one guards the number the customer agreed to pay.
     */
    @NotEmpty(message = "expectedPrices is required, one entry per cart line")
    @Valid
    List<ExpectedPrice> expectedPrices
) {
}
