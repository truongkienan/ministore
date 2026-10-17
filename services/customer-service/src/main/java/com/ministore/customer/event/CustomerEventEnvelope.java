package com.ministore.customer.event;

import java.time.Instant;
import java.util.UUID;

/**
 * The common outer shape from kafka-events.md. Only the payload varies.
 */
public record CustomerEventEnvelope(
    UUID eventId,
    String eventType,
    int schemaVersion,
    Instant occurredAt,
    String aggregateType,
    UUID aggregateId,
    String correlationId,
    CustomerRegisteredPayload payload
) {
}
