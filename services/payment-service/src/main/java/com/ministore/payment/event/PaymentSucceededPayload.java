package com.ministore.payment.event;

import com.ministore.payment.domain.Payment;

import java.time.Instant;
import java.util.UUID;

/**
 * `PaymentSucceeded` on `payment-events` — TASK-103.
 *
 * Fields exactly as kafka-events.md specifies, and the names matter: this must
 * deserialise into order-service's PaymentEventEnvelope.PaymentEventPayload,
 * which TASK-099 already built and which already consumes this topic. Getting
 * `method` wrong (it is not `paymentMethod` here, unlike on order-events) or
 * publishing `amount` as a number rather than a string would leave
 * order-service with a null field and an order that never reaches PAID.
 *
 * amount is a String via toPlainString(). kafka-events.md: "JSON numbers are
 * IEEE-754 doubles and cannot represent decimal money exactly. Every amount is
 * serialised as a decimal string and parsed into BigDecimal." toPlainString
 * rather than toString because the latter can emit scientific notation for
 * some scales, which no consumer parses.
 *
 * providerReference is NULL for COD — there is no provider. order-service's
 * consumer records it in the saga step detail and tolerates null, which the
 * TASK-099 tests already cover.
 */
public record PaymentSucceededPayload(
    UUID paymentId,
    UUID orderId,
    String orderNumber,
    UUID customerId,
    String method,
    String amount,
    String currency,
    String providerReference,
    Instant capturedAt
) {

    public static PaymentSucceededPayload of(Payment payment) {
        return new PaymentSucceededPayload(
            payment.getId(),
            payment.getOrderId(),
            payment.getOrderNumber(),
            payment.getCustomerId(),
            payment.getMethodCode(),
            payment.getCapturedAmount().toPlainString(),
            payment.getCurrency(),
            payment.getProviderReference(),
            Instant.now());
    }
}
