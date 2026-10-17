package com.ministore.customerauth.event;

import com.fasterxml.jackson.annotation.JsonRawValue;
import com.ministore.customerauth.domain.OutboxEvent;

import java.time.Instant;
import java.util.UUID;

/**
 * The common outer shape from kafka-events.md. Third copy, after catalog and
 * inventory — see the note on OutboxRelay.
 *
 * eventId is the outbox row's id, which the document names as the idempotency
 * key: a consumer that has seen this id has seen this event.
 *
 * @JsonRawValue on payload so the stored jsonb arrives as a nested object
 * rather than a re-encoded string.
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
