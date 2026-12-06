package com.ministore.payment.event;

import com.ministore.payment.domain.Payment;

import java.time.Instant;
import java.util.UUID;

/**
 * `PaymentRefunded` on `payment-events` — TASK-107.
 *
 * ---------------------------------------------------------------------------
 * THIS ONE IS NEW, AND IT IS NOT A `PaymentFailed`.
 * ---------------------------------------------------------------------------
 * `kafka-events.md` specified `PaymentSucceeded` and `PaymentFailed` in
 * TASK-008 and no refund event; TASK-107's description asks for "refund
 * events", so this is added and the document updated to match.
 *
 * **Conflating it with `PaymentFailed` would be a real defect.** A failed
 * payment never took the money, so order-service may cancel the order and
 * release the stock. A refund means money that HAD settled has gone back — the
 * order was real, the goods may already have shipped, and cancelling it would
 * release stock that physically left the warehouse. The two need opposite
 * handling, so they are different events.
 *
 * ---------------------------------------------------------------------------
 * ITS ONLY TRIGGER TODAY IS PAYPAL'S OWN WEBHOOK.
 * ---------------------------------------------------------------------------
 * Nothing in this project ISSUES a refund — there is no endpoint, no dashboard
 * button, and `TransactionType.REFUND` has had no writer since TASK-101. What
 * exists is `PAYMENT.CAPTURE.REFUNDED`, which PayPal sends when a refund is
 * issued from its own dashboard, and that is a real thing a shop does. So this
 * event reports refunds rather than causing them, and building the issuing
 * side is a task nobody has written yet.
 *
 * @param amount            what was refunded, which may be LESS than the
 *                          payment: PayPal allows partial refunds, so this is
 *                          taken from the webhook rather than from the payment.
 * @param providerReference PayPal's refund id, not the capture id. A payment
 *                          can be refunded more than once and each has its own.
 */
public record PaymentRefundedPayload(
    UUID paymentId,
    UUID orderId,
    String orderNumber,
    UUID customerId,
    String method,
    String amount,
    String currency,
    String providerReference,
    Instant refundedAt
) {

    public static PaymentRefundedPayload of(Payment payment, String amount,
                                            String providerReference) {
        return new PaymentRefundedPayload(
            payment.getId(),
            payment.getOrderId(),
            payment.getOrderNumber(),
            payment.getCustomerId(),
            payment.getMethodCode(),
            amount,
            payment.getCurrency(),
            providerReference,
            Instant.now());
    }
}
