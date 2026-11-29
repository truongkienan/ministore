package com.ministore.internalidentity;

import com.ministore.internalidentity.event.AuditEventListener;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
            String.class, eventId)).isEqualTo("ORDER_STATUS_CHANGE");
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
        /*
         * `LOGIN_SUCCEEDED` RATHER THAN THE `internal.login` THIS USED TO SAY —
         * TASK-210, and V5's CHECK constraint is what found it.
         *
         * The action is incidental to what this test asserts (a NULL
         * source_event_id must not block a second row), but it was a SECOND
         * lowercase dotted spelling in the codebase — the task's analysis had
         * found only order-service's. Nothing in `src/main` writes it, so
         * production was never affected and the constraint is safe; the fixture
         * simply predated the convention. The real actions this service writes
         * are all UPPER_SNAKE, and `LOGIN_SUCCEEDED` is one of them.
         */
        jdbc.update("""
            INSERT INTO audit_logs (id, action, resource_type, created_at)
            VALUES (gen_random_uuid(), 'LOGIN_SUCCEEDED', 'USER', now())
            """);
        jdbc.update("""
            INSERT INTO audit_logs (id, action, resource_type, created_at)
            VALUES (gen_random_uuid(), 'LOGIN_SUCCEEDED', 'USER', now())
            """);

        assertThat(count()).isEqualTo(2);
    }

    // --------------------------------------------------------------- the guards

    /**
     * UNPARSEABLE INPUT THROWS, as of TASK-203, and the inverted contract is
     * the point.
     *
     * This test previously asserted the opposite, and its reasoning was sound
     * at the time: "a rethrow would redeliver the same bad record forever and
     * stall every later event on that partition, including audit entries for
     * actions that did happen — a worse loss than the one record we cannot
     * read." That was a choice between two bad outcomes, because there was
     * nowhere else for the record to go.
     *
     * A dead-letter topic is the third outcome. The throw is how the record
     * reaches audit-events.dlt: common's DefaultErrorHandler classifies
     * JacksonException as non-retryable and parks it immediately, so the
     * partition moves on AND the record survives. For an audit trail that is
     * the difference between losing an entry and being able to say one could
     * not be read.
     *
     * Asserted against Jackson's BASE type, because the exact subclass depends
     * on how the input is malformed, and the error handler is configured
     * against the base for the same reason.
     */
    @Test
    void unparseableEventsThrowSoTheErrorHandlerCanParkThem() {
        org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> listener.onAuditEvent("not json at all"))
            .isInstanceOf(tools.jackson.core.JacksonException.class);

        // An empty object is unmappable too, which is not obvious:
        // AuditEventEnvelope declares `int schemaVersion`, a primitive, and
        // Jackson 3 refuses to map a missing value into one. Parking it is
        // right rather than accidental — kafka-events.md documents
        // schemaVersion on every envelope, so a message without one fails the
        // contract and deserves a human's attention.
        org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> listener.onAuditEvent("{}"))
            .isInstanceOf(tools.jackson.core.JacksonException.class);

        assertThat(count()).isZero();
    }

    /**
     * A WELL-FORMED record this consumer cannot act on is SKIPPED, not parked.
     *
     * Both of these map cleanly; they are rejected by the listener's own guards
     * rather than by Jackson. Keeping the two cases apart is what stops the DLT
     * filling with records that were never faults — a dead-letter topic whose
     * contents are mostly benign is one nobody will read.
     */
    @Test
    void wellFormedEventsThatCannotBeRecordedAreSkippedRatherThanParked() {
        // No eventId: nothing to deduplicate against, so recording it would risk
        // a duplicate that cannot be explained later.
        listener.onAuditEvent(
            "{\"eventType\":\"OrderStatusChanged\",\"schemaVersion\":1,"
                + "\"payload\":{\"action\":\"x\"}}");
        // No action, which is NOT NULL in audit_logs.
        listener.onAuditEvent("{\"eventId\":\"" + UUID.randomUUID()
            + "\",\"schemaVersion\":1,\"payload\":{}}");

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
               "action":"ORDER_STATUS_CHANGE","resourceType":"ORDER",
               "resourceId":"%s",
               "beforeState":{"orderNumber":"MS-20260921-0001","status":"CONFIRMED"},
               "afterState":{"orderNumber":"MS-20260921-0001","status":"CANCELLED",
                             "reason":"We could not fulfil this order",
                             "internalNote":"Warehouse mis-picked, absorbed the cost"},
               "ipAddress":"203.0.113.7","userAgent":"Mozilla/5.0",
               "occurredAt":"%s"}}
            """.formatted(eventId, occurredAt, orderId, actorId, orderId, occurredAt);
    }

    /**
     * THE CONSTRAINT V5 ADDED, asserted — TASK-210.
     *
     * The dashboard's audit filter is an EXACT match, so a second naming
     * convention makes rows UNFINDABLE rather than merely untidy. A CHECK is
     * stronger than a shared enum would have been: the enum binds callers that
     * use it, and the database catches every writer — a new service, a direct
     * INSERT, a repair script.
     *
     * Asserted in both directions, because a constraint that rejects everything
     * would pass the negative case alone.
     */
    @Test
    void theActionMustBeUpperSnakeCase() {
        assertThatThrownBy(() -> jdbc.update("""
            INSERT INTO audit_logs (id, action, resource_type, created_at)
            VALUES (gen_random_uuid(), 'order.status.change', 'ORDER', now())
            """))
            .as("a dotted action must be refused by the database, not merely "
                + "disappear from the dashboard's filter")
            .isInstanceOf(DataIntegrityViolationException.class);

        jdbc.update("""
            INSERT INTO audit_logs (id, action, resource_type, created_at)
            VALUES (gen_random_uuid(), 'ORDER_STATUS_CHANGE', 'ORDER', now())
            """);

        assertThat(count()).isEqualTo(1);
    }
}
