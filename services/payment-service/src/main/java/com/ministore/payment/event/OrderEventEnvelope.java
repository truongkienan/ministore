package com.ministore.payment.event;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.Instant;
import java.util.UUID;

/**
 * What payment-service reads off `order-events` — TASK-103.
 *
 * A LOCAL SUBSET, not a shared contract, which is the pattern every consumer in
 * this project follows: inventory-service, cart-service and order-service each
 * keep their own envelope holding only the fields they use. The alternative —
 * one shared record in `contracts` — would couple every consumer to every
 * producer's additions, and a consumer should tolerate fields it does not know.
 * That is what @JsonIgnoreProperties(ignoreUnknown = true) is for here:
 * `OrderCreated` carries a whole item list and a shipping address that this
 * service has no use for.
 *
 * eventId is the outbox row's id and therefore the IDEMPOTENCY KEY. Kafka
 * delivers at least once, and the relay can publish, crash before stamping
 * published_at, and publish the same row again.
 *
 * amount is a String because every price in this project travels as a decimal
 * string: JSON has one numeric type and most clients parse it as a double,
 * which cannot represent 0.1 exactly. kafka-events.md states the rule and
 * BigDecimal is what it is parsed into.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record OrderEventEnvelope(
    UUID eventId,
    String eventType,
    int schemaVersion,
    Instant occurredAt,
    String aggregateType,
    UUID aggregateId,
    String correlationId,
    OrderPayload payload
) {

    /**
     * The union of the two events this service acts on, which is why nearly
     * every field is nullable.
     *
     * `OrderCreated` brings the money and the method; `OrderDelivered` brings
     * only the identity of the order. Separate records per event type would be
     * tidier but would need the listener to pick a type before deserialising,
     * and the envelope shape is what tells it which type this is.
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record OrderPayload(
        UUID orderId,
        String orderNumber,
        UUID customerId,
        String customerEmail,
        String paymentMethod,
        String totalAmount,
        String currency,
        Instant deliveredAt
    ) {
    }
}
