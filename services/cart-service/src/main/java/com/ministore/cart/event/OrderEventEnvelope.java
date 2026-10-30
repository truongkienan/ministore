package com.ministore.cart.event;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.Instant;
import java.util.UUID;

/**
 * The envelope every event on every topic carries.
 *
 * `payload` is a TYPED record, not a String — the producer writes the payload
 * with @JsonRawValue so it lands as a real nested object, and Jackson parses it
 * straight into OrderPayload here. If the producer ever lost that annotation the
 * payload would arrive as an escaped string and this field would fail to bind,
 * which is the loud failure to prefer over a silently empty object.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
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
