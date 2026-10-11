package com.ministore.inventory.event;

import java.time.Instant;
import java.util.UUID;

/**
 * The outer shape every topic shares. eventId is the producing service's outbox
 * row id and the documented idempotency key — though this consumer does not need
 * it, because the composite primary key on inventories makes a redelivery a
 * no-op by construction. A consumer whose work is not naturally idempotent would
 * record eventId instead, as notification-service is specified to.
 */
public record ProductEventEnvelope(
    UUID eventId,
    String eventType,
    int schemaVersion,
    Instant occurredAt,
    String aggregateType,
    UUID aggregateId,
    String correlationId,
    ProductPayload payload
) {
}
