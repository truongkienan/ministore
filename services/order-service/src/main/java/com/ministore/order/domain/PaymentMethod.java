package com.ministore.order.domain;

/**
 * The two methods the requirements name, matching orders.payment_method's
 * ck_orders_payment_method CHECK exactly.
 *
 * An enum rather than a validated String so an unknown value is rejected by
 * deserialisation, before any upstream call is made — and so adding a third
 * method is a compile error at every switch rather than a runtime surprise at
 * the database constraint.
 */
public enum PaymentMethod {

    /** Online capture via PayPal. The saga in TASK-097 waits for PaymentSucceeded. */
    PAYPAL(true),

    /** Cash on delivery. No payment authorisation happens at checkout. */
    COD(false);

    private final boolean requiresOnlineCapture;

    PaymentMethod(boolean requiresOnlineCapture) {
        this.requiresOnlineCapture = requiresOnlineCapture;
    }

    /**
     * Whether checkout must wait for money before the order can be confirmed —
     * TASK-097.
     *
     * This mirrors `payment_methods.requires_online_capture`, which
     * docs/distributed-transactions.md names as the thing the saga should branch
     * on, "rather than the flow branching on a hard-coded COD string". That
     * column lives in PAYMENT-SERVICE's schema, so order-service cannot read it
     * without querying another service's database — forbidden by the
     * architecture, and the reason the doc's stated intent cannot be honoured
     * from here.
     *
     * A method on the enum is the nearest honest equivalent: it keeps the rule in
     * one place rather than spread across `if (method == COD)` at each call site,
     * and adding a third method is a compile-time obligation to say which side it
     * falls on. The duplication with payment-service's column is real and is the
     * price of the service boundary; if the two ever disagree, that column is
     * authoritative for payment and this is authoritative for whether the saga
     * waits.
     */
    public boolean requiresOnlineCapture() {
        return requiresOnlineCapture;
    }
}
