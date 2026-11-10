package com.ministore.payment.domain;

/**
 * The statuses docs/database-design.md specifies for payments.status.
 *
 * NOTE THE ABSENCE OF "PAID". TASK-103's description says a COD payment is
 * "marked PAID when delivery is confirmed", but PAID is an ORDER status, not a
 * payment one — the payment equivalent is CAPTURED. The two vocabularies meet
 * at PaymentSucceeded: payment-service captures, order-service decides that
 * means PAID. kafka-events.md puts it plainly: "payment-service never writes an
 * order status itself — the money boundary stays one-directional."
 */
public enum PaymentStatus {
    PENDING,
    AUTHORIZED,
    CAPTURED,
    FAILED,
    REFUNDED,
    CANCELLED
}
