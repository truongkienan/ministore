package com.ministore.common.outbox;

// com.fasterxml, not tools.jackson: Jackson 3 moved databind but kept the
// annotations package, so ObjectMapper is tools.jackson.databind while this
// annotation is not.
import com.fasterxml.jackson.annotation.JsonRawValue;

import java.time.Instant;
import java.util.UUID;

/**
 * The outer shape every message on every topic shares, per kafka-events.md.
 *
 * ONE COPY, SHARED BY FOUR SERVICES — TASK-202. The four it replaces were
 * BYTE-IDENTICAL apart from their package declaration, which made this the
 * safest of the moves: there was no behaviour to reconcile.
 *
 * eventId is the outbox row's id, which is every consumer's idempotency key:
 * Kafka delivers at least once, and the relay can publish, crash before
 * stamping published_at, and publish the same row again.
 *
 * occurredAt is the outbox row's created_at — when the business fact happened,
 * not when the relay got round to publishing it.
 *
 * payload is @JsonRawValue because it is already serialized JSON. Without it
 * Jackson would encode the string again and consumers would receive a quoted
 * blob instead of an object.
 *
 * This is the PRODUCING side only. The consuming services each keep their own
 * envelope record — OrderEventEnvelope, ProductEventEnvelope and the rest —
 * because a consumer deserializes a payload into its own type and tolerates
 * fields it does not know. Those are deliberately not unified here.
 */
public record EventEnvelope(
    UUID eventId,
    String eventType,
    int schemaVersion,
    Instant occurredAt,
    String aggregateType,
    UUID aggregateId,
    String correlationId,
    @JsonRawValue String payload
) {
    private static final int SCHEMA_VERSION = 1;

    public static EventEnvelope of(OutboxEvent event) {
        return new EventEnvelope(
            event.getId(),
            event.getEventType(),
            SCHEMA_VERSION,
            event.getCreatedAt(),
            event.getAggregateType(),
            event.getAggregateId(),
            event.getCorrelationId(),
            event.getPayload());
    }
}
