package com.ministore.order.event;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.Instant;
import java.util.UUID;

/**
 * An inventory event as it arrives — TASK-097.
 *
 * NOT EventEnvelope, and the difference matters. That record is for PUBLISHING:
 * its payload is a @JsonRawValue String so the outbox's stored JSON passes
 * through unescaped. Deserialising into it would give a String payload that then
 * needs a second parse, and the raw-value annotation does nothing on the way in.
 * This one types the payload instead.
 *
 * @JsonIgnoreProperties so a field inventory-service adds later is ignored rather
 * than fatal. A consumer that refuses unknown fields turns every producer-side
 * addition into a stalled partition, which is the opposite of what versioned
 * events are for — kafka-events.md's schemaVersion exists for changes that
 * actually break, not for additions.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record InventoryEventEnvelope(
    UUID eventId,
    String eventType,
    int schemaVersion,
    Instant occurredAt,
    String aggregateType,
    UUID aggregateId,
    String correlationId,
    InventoryEventPayload payload
) {

    /**
     * One record for both InventoryReserved and InventoryReservationFailed.
     *
     * Two records with a polymorphic deserialiser would be tidier in the type
     * system and worse here: the two payloads share orderId and variantId and
     * differ in three fields, and the listener switches on eventType anyway. A
     * field absent from the delivered variant is simply null, which is what
     * `requested`/`available`/`reason` are on a success.
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record InventoryEventPayload(
        UUID orderId,
        UUID variantId,
        UUID warehouseId,
        Integer quantity,
        Instant reservedAt,
        Integer requested,
        Integer available,
        String reason
    ) {
    }
}
