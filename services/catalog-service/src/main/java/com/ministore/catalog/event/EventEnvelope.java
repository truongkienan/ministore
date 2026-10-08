package com.ministore.catalog.event;

import com.fasterxml.jackson.annotation.JsonRawValue;
import com.ministore.catalog.domain.OutboxEvent;

import java.time.Instant;
import java.util.UUID;

/**
 * The outer shape every message on every topic shares, per kafka-events.md.
 *
 * eventId is the outbox row's id, which is every consumer's idempotency key:
 * Kafka delivers at least once, and the relay can publish, crash before stamping
 * published_at, and publish the same row again.
 *
 * occurredAt is the outbox row's created_at — when the business fact happened,
 * not when the relay got round to publishing it.
 *
 * payload is @JsonRawValue because it is already serialized JSON. Without it
 * Jackson would encode the string again and consumers would receive a quoted blob
 * instead of an object.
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
