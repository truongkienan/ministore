package com.ministore.inventory.event;

import java.time.Instant;
import java.util.UUID;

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
}
