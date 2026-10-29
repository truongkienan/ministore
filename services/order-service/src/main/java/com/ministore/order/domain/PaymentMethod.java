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
    PAYPAL,

    /** Cash on delivery. No payment authorisation happens at checkout. */
    COD
}
