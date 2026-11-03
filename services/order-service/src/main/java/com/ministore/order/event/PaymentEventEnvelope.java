package com.ministore.order.event;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.Instant;
import java.util.UUID;

/**
 * A payment event as it arrives — TASK-099.
 *
 * NOTHING PRODUCES THESE YET. payment-service does not exist until Phase 10, so
 * this consumer is built against the payload `kafka-events.md` specifies rather
 * than against an observed message. That is the opposite of the usual risk and
 * worth naming: TASK-097 found its inventory spec accurate in every field, and
 * `payment-events` is an INTERNAL contract — our own event shape, not PayPal's
 * API — so Q-007 unblocking Phase 10 should not change it. If it does, this
 * record is the single place that moves.
 *
 * Shaped like InventoryEventEnvelope and for the same reasons: not EventEnvelope
 * (whose @JsonRawValue payload is for publishing and does nothing inbound), and
 * @JsonIgnoreProperties so a field payment-service adds later is ignored rather
 * than stalling the partition.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record PaymentEventEnvelope(
    UUID eventId,
    String eventType,
    int schemaVersion,
    Instant occurredAt,
    String aggregateType,
    UUID aggregateId,
    String correlationId,
    PaymentEventPayload payload
) {

    /**
     * One record for both PaymentSucceeded and PaymentFailed.
     *
     * The two share seven fields and differ in three — `providerReference` and
     * `capturedAt` on success, `errorCode`/`errorMessage`/`failedAt` on failure.
     * A field absent from the delivered variant is simply null, and the listener
     * switches on eventType anyway.
     *
     * `amount` is a String because every price in this project travels as a
     * decimal string: JSON has one numeric type and most clients parse it as a
     * double, which cannot represent 0.1 exactly.
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PaymentEventPayload(
        UUID paymentId,
        UUID orderId,
        String orderNumber,
        UUID customerId,
        String method,
        String amount,
        String currency,
        String providerReference,
        Instant capturedAt,
        String errorCode,
        String errorMessage,
        Instant failedAt
    ) {
    }
}
