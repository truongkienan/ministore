package com.ministore.internalidentity.event;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * An administrative action performed in another service, to be recorded in
 * audit_logs — TASK-096 Stage B.
 *
 * The field names mirror audit_logs' columns, which is deliberate on both sides:
 * the producer shaped the payload like the destination so this consumer maps it
 * straight onto a row, with one fewer place to make a mistake.
 *
 * `beforeState` and `afterState` are Maps, matching AuditLog's JSONB columns.
 * The producer sends them as nested objects rather than pre-serialised strings
 * precisely so no parsing happens here — a string would have been escaped on the
 * way out and would need unescaping on the way in, which is the double-encoding
 * defect this project has hit before with JSONB.
 *
 * `occurredAt` is when the action HAPPENED. The consumer must use it rather than
 * now(), or every audit row would be stamped with whenever this service caught
 * up — AuditLog.fromEvent exists for exactly that.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record AuditEntryPayload(
    UUID actorId,
    String actorUsername,
    String action,
    String resourceType,
    String resourceId,
    Map<String, Object> beforeState,
    Map<String, Object> afterState,
    String ipAddress,
    String userAgent,
    Instant occurredAt
) {
}
