package com.ministore.internalidentity.service;

import com.ministore.internalidentity.domain.AuditLog;
import com.ministore.internalidentity.event.AuditEntryPayload;
import com.ministore.internalidentity.repository.AuditLogRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * Writes an audit row that came from another service — TASK-096 Stage B.
 *
 * SEPARATE from AuditService, which records this service's OWN operations with
 * Propagation.MANDATORY because those writes must join the transaction of the
 * thing they describe. A consumed event has no such transaction: the action
 * already committed in another service, and this row is the record catching up.
 * Reusing AuditService would mean relaxing its MANDATORY, which is the guarantee
 * that keeps a local audit row from committing while its operation rolls back.
 *
 * A SEPARATE BEAN from AuditEventListener for the same reason
 * OrderWriter is separate from OrderCreationService: the unique-index violation
 * that makes this idempotent marks its transaction rollback-only, so the catch
 * has to sit outside the transaction — and calling a @Transactional method on
 * `this` would bypass the proxy entirely.
 */
@Service
public class ConsumedAuditWriter {

    private final AuditLogRepository auditLogs;

    public ConsumedAuditWriter(AuditLogRepository auditLogs) {
        this.auditLogs = auditLogs;
    }

    /**
     * Its own transaction — REQUIRED, not MANDATORY. The listener has none, and
     * requiring one would make every consumed event fail.
     *
     * The insert IS the deduplication. No existsBySourceEventId check first:
     * that would be a read-then-write where two concurrent deliveries both find
     * nothing, both insert, and one fails on the index anyway having already
     * done the work. The caller catches the violation instead — the same shape
     * orders.idempotency_key uses in order-service.
     */
    @Transactional
    public void record(UUID sourceEventId, AuditEntryPayload entry) {
        auditLogs.save(AuditLog.fromEvent(
            sourceEventId,
            // The moment the action happened, not the moment we consumed it.
            // AuditLog.onInsert only stamps now() when this is null, so passing
            // it through is what keeps the trail honest about timing.
            entry.occurredAt(),
            entry.actorId(),
            entry.actorUsername(),
            entry.action(),
            entry.resourceType(),
            entry.resourceId(),
            entry.beforeState(),
            entry.afterState(),
            entry.ipAddress(),
            entry.userAgent()));
    }
}
