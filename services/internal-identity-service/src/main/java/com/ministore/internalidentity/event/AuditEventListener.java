package com.ministore.internalidentity.event;

import com.ministore.internalidentity.service.ConsumedAuditWriter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * Records administrative actions performed in other services — TASK-096 Stage B,
 * and internal-identity's first consumer of anything.
 *
 * WHY THIS EXISTS AT ALL. audit_logs belongs to this service: database-design.md
 * says so, and no other service may write to its database. order-service needs
 * to record a status override, so the options were a synchronous call into this
 * service, a local audit table there, or an event. An event is the only one
 * where the audit cannot be lost while the action commits — a failed POST would
 * leave the action done with no record of it, which is precisely what an audit
 * trail exists to make impossible.
 *
 * NOT @Transactional, deliberately. The write is, and the duplicate recovery
 * must sit OUTSIDE it: a unique-index violation marks its transaction
 * rollback-only, so catching it here and continuing is only possible because the
 * transactional work is in another bean. order-service's
 * OrderCreationService/OrderWriter split exists for the same reason.
 */
@Component
public class AuditEventListener {

    private static final Logger log = LoggerFactory.getLogger(AuditEventListener.class);

    private final ObjectMapper objectMapper;
    private final ConsumedAuditWriter writer;

    public AuditEventListener(ObjectMapper objectMapper, ConsumedAuditWriter writer) {
        this.objectMapper = objectMapper;
        this.writer = writer;
    }

    /**
     * The topic name is a literal rather than a constant from a shared class,
     * because the only alternative would be importing order-service's
     * KafkaConfig — and a consumer must not depend on its producer's module.
     * kafka-events.md is the contract that keeps the two strings in step.
     */
    @KafkaListener(topics = "audit-events",
        groupId = "internal-identity-service.audit-events")
    public void onAuditEvent(String message) {
        // NOT CAUGHT, as of TASK-203, and this listener is the one that changes
        // most.
        //
        // Its comment used to say "logged and dropped, NEVER rethrown", because
        // a rethrow would have stalled the partition and cost the audit entries
        // behind it — "a worse loss than the one record we cannot read". That
        // reasoning was sound and it was a choice between two bad outcomes.
        //
        // A dead-letter topic is the third outcome. The record leaves the
        // partition AND survives, so an audit trail no longer silently loses
        // entries it could not parse — which matters more here than anywhere
        // else, since the whole value of audit_logs is being able to say what
        // happened and admit when it cannot.
        AuditEventEnvelope envelope = objectMapper.readValue(message, AuditEventEnvelope.class);

        if (envelope.eventId() == null) {
            // Without it there is no idempotency key, so a redelivery would
            // write a second row. Refusing is better than recording something
            // that may be recorded twice — an audit trail with unexplained
            // duplicates is harder to trust than one with a logged gap.
            log.error("Skipping audit event with no eventId; cannot deduplicate");
            return;
        }

        AuditEntryPayload entry = envelope.payload();
        if (entry == null || entry.action() == null || entry.resourceType() == null) {
            // action and resource_type are NOT NULL in audit_logs, so this would
            // fail at insert anyway. Refusing here makes the reason legible.
            log.error("Skipping audit event {} with no action or resource type",
                envelope.eventId());
            return;
        }

        try {
            writer.record(envelope.eventId(), entry);
            log.info("Recorded {} on {} {} by {}", entry.action(), entry.resourceType(),
                entry.resourceId(), entry.actorUsername());

        } catch (DataIntegrityViolationException ex) {
            // The unique index on source_event_id arbitrated: this event has
            // already been recorded. At-least-once delivery means this is
            // expected rather than exceptional, which is why it is debug and not
            // a warning.
            log.debug("Audit event {} was already recorded; ignoring the redelivery",
                envelope.eventId());
        }
    }
}
