package com.ministore.order;

import com.ministore.order.domain.OrderStatus;
import com.ministore.order.service.OrderStatusService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The producer half of the audit trail — TASK-096 Stage B.
 *
 * Asserts on outbox ROWS rather than on Kafka, because the outbox is where the
 * guarantee lives: the audit entry and the status change commit together or
 * neither does. OutboxRelayTest covers the publish, and whether the row reaches
 * internal-identity is that service's AuditEventConsumerTest.
 *
 * The relay is off here, so nothing drains the rows this inspects.
 */
@TestPropertySource(properties = {
    "spring.kafka.bootstrap-servers=localhost:1",
    "ministore.outbox.relay.enabled=false"
})
class AuditTrailTest extends AbstractIntegrationTest {

    @Autowired private OrderStatusService statuses;

    // ------------------------------------------------------- who gets audited

    /**
     * A staff transition is an override, and TASK-049 asks for those to be
     * audited.
     */
    @Test
    void aStaffTransitionQueuesAnAuditEntry() {
        UUID orderId = insertOrder("PENDING");

        statuses.transition(orderId, OrderStatus.CANCELLED,
            "We could not fulfil this order",
            "Warehouse mis-picked, absorbed the cost",
            "internal-user-7");

        assertThat(auditRows()).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
            SELECT event_type FROM outbox_events WHERE aggregate_type = 'AUDIT'
            """, String.class)).isEqualTo("OrderStatusChanged");
    }

    /**
     * A SYSTEM transition is NOT an override. order_status_history already
     * records it with its actor, so auditing it would duplicate that table while
     * adding nothing audit_logs is for — its value is the cross-resource
     * question "what did this person do?", and a machine is not a person.
     */
    @Test
    void aSystemTransitionQueuesNoAuditEntry() {
        UUID orderId = insertOrder("PENDING");

        statuses.transition(orderId, OrderStatus.PAID, "PaymentSucceeded", null, "SYSTEM");

        assertThat(auditRows()).isZero();
        // The business event is still queued — only the AUDIT row is absent.
        assertThat(jdbc.queryForObject("""
            SELECT count(*) FROM order_status_history
            """, Integer.class)).isEqualTo(1);
    }

    /** A customer cancelling their own order is likewise not an override. */
    @Test
    void aCustomerTransitionQueuesNoAuditEntry() {
        UUID orderId = insertOrder("PENDING");

        statuses.transition(orderId, OrderStatus.CANCELLED,
            "Changed my mind", null, "CUSTOMER");

        assertThat(auditRows()).isZero();
    }

    // ----------------------------------------------------------- what it holds

    /**
     * The internal note belongs in the audit precisely because audit_logs is
     * staff-only by construction — unlike the tracking timeline that Stage A
     * split it away from. The same note must appear here and NOT there, and
     * OrderTrackingApiTest asserts the other half.
     */
    @Test
    void theAuditPayloadCarriesTheInternalNoteAndTheReason() {
        UUID orderId = insertOrder("PENDING");

        statuses.transition(orderId, OrderStatus.CANCELLED,
            "We could not fulfil this order",
            "Customer abusive on the phone, flag the account",
            "internal-user-7");

        assertThat(jdbc.queryForObject("""
            SELECT payload->'afterState'->>'internalNote' FROM outbox_events
            WHERE aggregate_type = 'AUDIT'
            """, String.class)).isEqualTo("Customer abusive on the phone, flag the account");

        assertThat(jdbc.queryForObject("""
            SELECT payload->'afterState'->>'reason' FROM outbox_events
            WHERE aggregate_type = 'AUDIT'
            """, String.class)).isEqualTo("We could not fulfil this order");
    }

    /**
     * beforeState and afterState are JSON OBJECTS, not escaped strings — proved
     * by querying inside them. Pre-serialised strings would have arrived as a
     * quoted blob and these would be null, which is the double-encoding defect
     * the first draft of this payload had.
     */
    @Test
    void bothStatesAreQueryableJson() {
        UUID orderId = insertOrder("CONFIRMED");

        statuses.transition(orderId, OrderStatus.PROCESSING, "Picking", null, "internal-user-7");

        assertThat(jdbc.queryForObject("""
            SELECT payload->'beforeState'->>'status' FROM outbox_events
            WHERE aggregate_type = 'AUDIT'
            """, String.class)).isEqualTo("CONFIRMED");
        assertThat(jdbc.queryForObject("""
            SELECT payload->'afterState'->>'status' FROM outbox_events
            WHERE aggregate_type = 'AUDIT'
            """, String.class)).isEqualTo("PROCESSING");
    }

    /**
     * The order number travels in BOTH states so an audit row stays readable
     * without joining to an order that may since have been cancelled or purged —
     * and the join would cross a service boundary, which is forbidden anyway.
     */
    @Test
    void theOrderNumberTravelsInBothStates() {
        UUID orderId = insertOrder("PENDING");

        statuses.transition(orderId, OrderStatus.CANCELLED, "no stock", null, "internal-user-7");

        assertThat(jdbc.queryForObject("""
            SELECT payload->'beforeState'->>'orderNumber' FROM outbox_events
            WHERE aggregate_type = 'AUDIT'
            """, String.class)).startsWith("MS-");
        assertThat(jdbc.queryForObject("""
            SELECT payload->'afterState'->>'orderNumber' FROM outbox_events
            WHERE aggregate_type = 'AUDIT'
            """, String.class)).startsWith("MS-");
    }

    /**
     * No security context in this test, so there is no token to read an actor
     * from. actorUsername falls back to SYSTEM rather than null, because an
     * audit row with a blank actor is harder to read than one that says so —
     * and actorId stays null, which audit_logs documents as meaning exactly
     * that.
     */
    @Test
    void withNoTokenTheActorIsRecordedAsSystemRatherThanBlank() {
        UUID orderId = insertOrder("PENDING");

        statuses.transition(orderId, OrderStatus.CANCELLED, "no stock", null, "internal-user-7");

        assertThat(jdbc.queryForObject("""
            SELECT payload->>'actorUsername' FROM outbox_events WHERE aggregate_type = 'AUDIT'
            """, String.class)).isEqualTo("SYSTEM");
        assertThat(jdbc.queryForObject("""
            SELECT payload->>'actorId' FROM outbox_events WHERE aggregate_type = 'AUDIT'
            """, String.class)).isNull();
    }

    // ------------------------------------------------------------ transactional

    /**
     * The audit entry shares the status change's transaction, which is what
     * AuditWriter's Propagation.MANDATORY enforces. A refused transition
     * therefore leaves no audit row — the same guarantee TASK-093 gives for the
     * history row.
     */
    @Test
    void anIllegalTransitionQueuesNoAuditEntry() {
        UUID orderId = insertOrder("DELIVERED");

        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
            statuses.transition(orderId, OrderStatus.PROCESSING, "no", "note", "internal-user-7"))
            .isInstanceOf(com.ministore.common.exception.ConflictException.class);

        assertThat(auditRows()).isZero();
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM order_status_history", Integer.class)).isZero();
    }

    /**
     * AUDIT rows and ORDER rows share one outbox table and are told apart by
     * aggregate_type, which is what OutboxRelay routes on. If this ever returns
     * the wrong value an audit record would be published to order-events, where
     * internal-identity is not listening.
     */
    @Test
    void theAggregateTypeIsAuditSoTheRelayCanRouteIt() {
        UUID orderId = insertOrder("PENDING");

        statuses.transition(orderId, OrderStatus.CANCELLED, "no stock", null, "internal-user-7");

        assertThat(jdbc.queryForList("""
            SELECT aggregate_type FROM outbox_events
            """, String.class)).containsExactly("AUDIT");
    }

    // ------------------------------------------------------------- the fixtures

    private Integer auditRows() {
        return jdbc.queryForObject(
            "SELECT count(*) FROM outbox_events WHERE aggregate_type = 'AUDIT'", Integer.class);
    }

    private UUID insertOrder(String status) {
        UUID id = UUID.randomUUID();
        String suffix = id.toString().substring(0, 8);

        jdbc.update("""
            INSERT INTO orders (
                id, order_number, idempotency_key, customer_id,
                customer_email, customer_name, status, payment_method, currency,
                subtotal_amount, shipping_amount, discount_amount, total_amount,
                shipping_recipient_name, shipping_phone, shipping_line1,
                shipping_ward_name, shipping_province_name, shipping_country_name,
                placed_at)
            VALUES (?, ?, ?, ?, 'probe@example.invalid', 'Probe Customer', ?, 'COD', 'VND',
                    125.0000, 0.0000, 0.0000, 125.0000,
                    'Probe Recipient', '0900000000', '1 Probe Street',
                    'Probe Ward', 'Probe Province', 'Vietnam', ?)
            """,
            id, "MS-AUD-" + suffix, "key-" + suffix, UUID.randomUUID(), status,
            java.sql.Timestamp.from(Instant.now().minus(1, ChronoUnit.DAYS)));

        return id;
    }
}
