package com.ministore.payment.event;

import com.ministore.payment.domain.Payment;

import java.time.Instant;
import java.util.UUID;

/**
 * `PaymentFailed` on `payment-events` — TASK-107.
 *
 * The shape is `docs/kafka-events.md`'s, field for field. It was specified in
 * TASK-008 and is implemented here unchanged; order-service consumes it and
 * decides what it means, because payment-service never writes an order status
 * itself. The money boundary stays one-directional.
 *
 * `amount` is a String via `toPlainString()`, for the reason the document
 * gives: JSON numbers are IEEE-754 doubles and cannot represent decimal money
 * exactly. `toPlainString` rather than `toString` because the latter can emit
 * scientific notation.
 *
 * **It is the AMOUNT, not the captured amount**, unlike `PaymentSucceeded`.
 * Nothing was captured — `capturedAmount` is zero here — and sending zero would
 * tell a consumer the order was worth nothing rather than that it went unpaid.
 *
 * @param errorCode    PayPal's own code where there is one, carried through
 *                     rather than flattened: the storefront can only act on
 *                     what it is told, and a declined card and an expired
 *                     approval need different words to the customer.
 * @param errorMessage the human-readable reason. Never PayPal's raw response
 *                     body, which can echo payer detail.
 */
public record PaymentFailedPayload(
    UUID paymentId,
    UUID orderId,
    String orderNumber,
    UUID customerId,
    String method,
    String amount,
    String currency,
    String errorCode,
    String errorMessage,
    Instant failedAt
) {

    public static PaymentFailedPayload of(Payment payment, String errorCode,
                                          String errorMessage) {
        return new PaymentFailedPayload(
            payment.getId(),
            payment.getOrderId(),
            payment.getOrderNumber(),
            payment.getCustomerId(),
            payment.getMethodCode(),
            payment.getAmount().toPlainString(),
            payment.getCurrency(),
            errorCode,
            errorMessage,
            Instant.now());
    }
}
