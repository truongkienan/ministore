package com.ministore.order.event;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * An administrative action, on its way to internal-identity's audit_logs.
 *
 * WHY AN EVENT RATHER THAN A CALL. `audit_logs` belongs to
 * internal-identity-service — database-design.md's ownership map says so, and
 * no other service may write to its database. The alternatives were a
 * synchronous POST to internal-identity, or a local audit table here.
 *
 * A synchronous call is the dual-write failure the outbox exists to prevent:
 * the status change commits, then the audit call fails, and the action happened
 * with no record of it. That is precisely the failure an audit trail is supposed
 * to make impossible, so building it that way would be self-defeating.
 * `ProductEventPublisher`'s comment in catalog-service spells out the same
 * reasoning for events.
 *
 * A local table would be transactional but splits "every sensitive action
 * produces exactly one audit record that is QUERYABLE" — TASK-049's expected
 * result — across two databases, and querying across services is the one thing
 * this architecture forbids.
 *
 * So the entry is written to order-service's own outbox inside the status-change
 * transaction, and internal-identity consumes it. It cannot be lost, and
 * audit_logs stays where it is owned. The cost is that the record is eventually
 * consistent, which for a trail read after the fact is not a cost at all.
 *
 * FIELD NAMES MIRROR audit_logs' columns deliberately. The consumer maps this
 * straight onto a row, and a payload shaped like the destination is one fewer
 * place to make a mistake.
 */
public record AuditEntryPayload(

    /** Null for a system action. audit_logs.actor_id is nullable for this. */
    UUID actorId,

    /**
     * Denormalised on purpose, matching the column's own note: "survives user
     * deletion". An audit row that resolves its actor by join stops being
     * readable the moment that user is removed.
     */
    String actorUsername,

    /** Dotted, like the column's examples `role.assign` and `product.delete`. */
    String action,

    String resourceType,

    /** A String, because audit_logs.resource_id is VARCHAR — target ids vary. */
    String resourceId,

    /**
     * A MAP, not a pre-serialised JSON string.
     *
     * A string here would be escaped when this payload is serialised and would
     * arrive at the consumer as text to parse again — double-encoding, the
     * defect @JsonRawValue exists to avoid in EventEnvelope. A map is serialised
     * as a nested object and deserialises straight into the Map<String, Object>
     * that audit_logs' JSONB columns are mapped to.
     *
     * For a status change these hold the statuses either side. The shape is
     * deliberately unconstrained, because what "before" means differs per
     * action.
     */
    Map<String, Object> beforeState,

    Map<String, Object> afterState,

    /**
     * From the request that caused the action. Captured HERE, on the request
     * thread, because the relay runs on a scheduler and internal-identity sees
     * only a Kafka record — neither can recover it later.
     *
     * audit_logs.ip_address is INET, so a value that is not an address would be
     * rejected at insert; null is preferred to a guess.
     */
    String ipAddress,

    String userAgent,

    /**
     * When the action happened, not when the record was consumed. The consumer
     * must use this rather than now(), or every audit row would be stamped with
     * whenever the consumer happened to catch up.
     */
    Instant occurredAt
) {
}
