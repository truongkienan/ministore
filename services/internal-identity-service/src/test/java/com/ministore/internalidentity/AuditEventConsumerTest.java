package com.ministore.internalidentity;

import com.ministore.internalidentity.event.AuditEventListener;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Recording an administrative action performed in another service —
 * TASK-096 Stage B, and this service's first consumer of anything.
 *
 * The listener is invoked DIRECTLY with a crafted envelope, as
 * customer-service's CustomerEventTest and cart-service's
 * CartClearedOnOrderTest do. That tests the parsing, the guards, the timestamp
 * handling and the idempotency. What it deliberately does not test is the
 * @KafkaListener wiring — topic name, group id, deserializers — which needs a
 * broker; saying so is better than implying a direct call proves delivery.
 */
class AuditEventConsumerTest extends AbstractIntegrationTest {

    @Autowired private AuditEventListener listener;

    private final UUID orderId = UUID.randomUUID();
    private final UUID actorId = UUID.randomUUID();

    @BeforeEach
    void clearAuditLogs() {
        // This service writes audit rows for its own operations too — a login in
        // another test class leaves rows behind, and the container is shared.
        jdbc.update("DELETE FROM audit_logs");
    }

    // ----------------------------------------------------------------- the write

    @Test
    void anAuditEventBecomesOneRow() {
        UUID eventId = UUID.randomUUID();

        listener.onAuditEvent(envelope(eventId, Instant.now()));

        assertThat(count()).isEqualTo(1);
        assertThat(jdbc.queryForObject(
            "SELECT action FROM audit_logs WHERE source_event_id = ?",
            String.class, eventId)).isEqualTo("order.status.change");
        assertThat(jdbc.queryForObject(
            "SELECT actor_username FROM audit_logs WHERE source_event_id = ?",
            String.class, eventId)).isEqualTo("an.truong");
        assertThat(jdbc.queryForObject(
            "SELECT resource_id FROM audit_logs WHERE source_event_id = ?",
            String.class, eventId)).isEqualTo(orderId.toString());
    }

    /**
     * THE assertion this suite exists for beyond the obvious one.
     *
     * created_at must be when the action HAPPENED, not when this service
     * consumed it. AuditLog's @PrePersist used to stamp now() unconditionally,
     * which would have made every consumed row read as if the change occurred at
     * catch-up time — a quiet falsification in a trail whose entire purpose is
     * answering "when".
     */
    @Test
    void createdAtIsWhenTheActionHappenedNotWhenItWasConsumed() {
        Instant threeHoursAgo = Instant.now().minus(3, ChronoUnit.HOURS);
        UUID eventId = UUID.randomUUID();

        listener.onAuditEvent(envelope(eventId, threeHoursAgo));

        Instant stored = jdbc.queryForObject(
            "SELECT created_at FROM audit_logs WHERE source_event_id = ?",
            Instant.class, eventId);

        assertThat(stored).isCloseTo(threeHoursAgo,
            org.assertj.core.api.Assertions.within(1, ChronoUnit.SECONDS));
    }

    /**
     * beforeState and afterState arrive as JSON OBJECTS, not escaped strings.
     * Querying them with ->> proves it — if the producer had sent pre-serialised
     * strings, the column would hold a quoted blob and these would be null.
     */
    @Test
    void theStatesAreStoredAsQueryableJsonNotEscapedText() {
        UUID eventId = UUID.randomUUID();

        listener.onAuditEvent(envelope(eventId, Instant.now()));

        assertThat(jdbc.queryForObject(
            "SELECT before_state->>'status' FROM audit_logs WHERE source_event_id = ?",
            String.class, eventId)).isEqualTo("CONFIRMED");
        assertThat(jdbc.queryForObject(
            "SELECT after_state->>'status' FROM audit_logs WHERE source_event_id = ?",
            String.class, eventId)).isEqualTo("CANCELLED");
        assertThat(jdbc.queryForObject(
            "SELECT after_state->>'internalNote' FROM audit_logs WHERE source_event_id = ?",
            String.class, eventId)).isEqualTo("Warehouse mis-picked, absorbed the cost");
    }

    // ---------------------------------------------------------------- idempotency

    /**
     * At-least-once delivery means this happens. The unique index on
     * source_event_id is what makes TASK-049's "exactly one audit record" hold,
     * and the listener catches the violation rather than letting it surface.
     */
    @Test
    void aRedeliveredEventProducesExactlyOneRow() {
        UUID eventId = UUID.randomUUID();
        String event = envelope(eventId, Instant.now());

        listener.onAuditEvent(event);
        listener.onAuditEvent(event);
        listener.onAuditEvent(event);

        assertThat(count()).isEqualTo(1);
    }

    /** Different events are not deduplicated against each other. */
    @Test
    void twoDistinctEventsProduceTwoRows() {
        listener.onAuditEvent(envelope(UUID.randomUUID(), Instant.now()));
        listener.onAuditEvent(envelope(UUID.randomUUID(), Instant.now()));

        assertThat(count()).isEqualTo(2);
    }

    /**
     * Rows this service writes for its own operations have no source event, and
     * the unique index must not stop a second one. PostgreSQL permits many NULLs
     * in a unique index, which is the whole reason the column is nullable.
     */
    @Test
    void locallyWrittenRowsWithNoSourceEventAreUnconstrained() {
        jdbc.update("""
            INSERT INTO audit_logs (id, action, resource_type, created_at)
            VALUES (gen_random_uuid(), 'internal.login', 'USER', now())
            """);
        jdbc.update("""
            INSERT INTO audit_logs (id, action, resource_type, created_at)
            VALUES (gen_random_uuid(), 'internal.login', 'USER', now())
            """);

        assertThat(count()).isEqualTo(2);
    }

    // --------------------------------------------------------------- the guards

    /**
     * Each guard is a delivery this consumer must survive WITHOUT throwing — a
     * rethrow would redeliver the same bad record forever and stall every later
     * event on that partition, including audit entries for actions that did
     * happen. That is a worse loss than the one record we cannot read.
     */
    @Test
    void malformedEventsAreSkippedRatherThanThrown() {
        listener.onAuditEvent("not json at all");
        listener.onAuditEvent("{}");
        // No eventId: nothing to deduplicate against, so recording it would risk
        // a duplicate that cannot be explained later.
        listener.onAuditEvent("{\"eventType\":\"OrderStatusChanged\",\"payload\":{\"action\":\"x\"}}");
        // No action, which is NOT NULL in audit_logs.
        listener.onAuditEvent("{\"eventId\":\"" + UUID.randomUUID() + "\",\"payload\":{}}");

        assertThat(count()).isZero();
    }

    // ------------------------------------------------------------- the fixtures

    private Integer count() {
        return jdbc.queryForObject("SELECT count(*) FROM audit_logs", Integer.class);
    }

    /**
     * Shaped exactly as kafka-events.md documents OrderStatusChanged, so a
     * change to the published contract breaks this rather than passing against a
     * payload only this test believes in.
     */
    private String envelope(UUID eventId, Instant occurredAt) {
        return """
            {"eventId":"%s","eventType":"OrderStatusChanged","schemaVersion":1,
             "occurredAt":"%s","aggregateType":"AUDIT","aggregateId":"%s",
             "correlationId":"c-1",
             "payload":{
               "actorId":"%s","actorUsername":"an.truong",
               "action":"order.status.change","resourceType":"ORDER",
               "resourceId":"%s",
               "beforeState":{"orderNumber":"MS-20260921-0001","status":"CONFIRMED"},
               "afterState":{"orderNumber":"MS-20260921-0001","status":"CANCELLED",
                             "reason":"We could not fulfil this order",
                             "internalNote":"Warehouse mis-picked, absorbed the cost"},
               "ipAddress":"203.0.113.7","userAgent":"Mozilla/5.0",
               "occurredAt":"%s"}}
            """.formatted(eventId, occurredAt, orderId, actorId, orderId, occurredAt);
    }
}
