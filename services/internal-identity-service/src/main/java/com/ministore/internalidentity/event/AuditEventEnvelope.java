package com.ministore.internalidentity.event;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.Instant;
import java.util.UUID;

/**
 * The envelope every event on every topic carries — internal-identity's own
 * copy, TASK-096 Stage B.
 *
 * `eventId` is the field this service cares about most: it becomes
 * audit_logs.source_event_id, and the unique index on that column is what makes
 * at-least-once delivery produce exactly one audit record.
 *
 * A LOCAL copy rather than an import from order-service, as every other
 * consumer in this project does. The published contract is kafka-events.md; a
 * consumer reading six fields should not recompile when the producer adds a
 * seventh.
 *
 * `payload` is a typed record, not a String — the producer writes it with
 * @JsonRawValue so it lands as a real nested object. If that annotation were
 * ever lost the payload would arrive as an escaped string and this field would
 * fail to bind, which is the loud failure to prefer over a silently empty one.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record AuditEventEnvelope(
    UUID eventId,
    String eventType,
    int schemaVersion,
    Instant occurredAt,
    String aggregateType,
    UUID aggregateId,
    String correlationId,
    AuditEntryPayload payload
) {
}
