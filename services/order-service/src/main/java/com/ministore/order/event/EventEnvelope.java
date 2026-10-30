package com.ministore.order.event;

import com.fasterxml.jackson.annotation.JsonRawValue;
import com.ministore.order.domain.OutboxEvent;

import java.time.Instant;
import java.util.UUID;

/**
 * The wrapper every event on every topic carries, per kafka-events.md.
 *
 * THE FOURTH COPY, alongside catalog-service, customer-auth-service and
 * inventory-service. Deliberate — see OutboxEvent's comment and TASK-202, which
 * carries the extraction so it happens on purpose rather than squeezed into an
 * order-creation task.
 *
 * @JsonRawValue on payload is load-bearing. The outbox stores the payload as
 * JSON text; without it Jackson would serialise that text as a STRING, escaping
 * every quote, and consumers would receive a quoted blob instead of an object.
 * That is the double-encoding defect this project has hit before with JSONB.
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
