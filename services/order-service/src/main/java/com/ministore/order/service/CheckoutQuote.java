package com.ministore.order.service;

import com.ministore.order.domain.PaymentMethod;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * A validated, priced checkout — the single output of CheckoutValidationService
 * and the single input TASK-092 will build an order from.
 *
 * It carries EVERY column of orders and order_items deliberately, so TASK-092
 * never needs to fetch, derive or accept an amount from anywhere else. That is
 * what closes the gap TASK-090 recorded: no CHECK constraint can tie
 * orders.subtotal_amount to SUM(order_items.line_total), because a CHECK cannot
 * reference another table. If exactly one method computes these numbers and no
 * code path writes one that came from a request, the invariant holds by
 * construction instead of by constraint.
 *
 * Nothing persisted. TASK-091 is checkout PREPARATION — the schema has no status
 * for a quote (PENDING means placed, and placed_at is NOT NULL), and the cart is
 * not cleared until TASK-092's order commits.
 */
public record CheckoutQuote(

    // --- who, snapshotted ---
    UUID customerId,
    String customerEmail,
    String customerName,

    // --- what ---
    List<QuotedLine> lines,

    /** Shared by every line; the cart already refuses a second currency. */
    String currency,

    // --- money, all computed here ---
    BigDecimal subtotalAmount,

    /**
     * Always ZERO. architecture.md defers shipping-service: "No carrier
     * integration is required", so nothing computes a rate. The column exists
     * so it need not be added later.
     */
    BigDecimal shippingAmount,

    /**
     * Always ZERO. architecture.md defers promotion-service:
     * "orders.discount_amount exists so the column need not be added later, but
     * nothing computes it yet. No promotion mechanism is in the requirements."
     */
    BigDecimal discountAmount,

    /**
     * subtotal + shipping − discount, which ck_orders_total enforces in the
     * database. While the two above are zero this equals the subtotal, and the
     * arithmetic is written out anyway so that giving either a real value is a
     * one-line change here rather than a hunt for where totals are summed.
     */
    BigDecimal totalAmount,

    // --- where, snapshotted as plain text ---
    // orders references NO address id: customer_addresses rows can be edited or
    // deleted, and a past order must not change when they are.
    String shippingRecipientName,
    String shippingPhone,
    String shippingLine1,
    String shippingWardName,
    String shippingProvinceName,
    String shippingCountryName,

    /** Analytics only, nullable, no FK — wards live in address-service. */
    Integer shippingWardCode,

    // --- how ---
    PaymentMethod paymentMethod
) {
}
