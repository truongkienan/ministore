package com.ministore.inventory.event;

import com.fasterxml.jackson.annotation.JsonRawValue;
import com.ministore.inventory.domain.OutboxEvent;

import java.time.Instant;
import java.util.UUID;

/**
 * The outer shape every message on every topic shares.
 *
 * payload is @JsonRawValue because it is already serialized JSON — without it
 * Jackson encodes the string again and consumers receive a quoted blob instead
 * of an object.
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
