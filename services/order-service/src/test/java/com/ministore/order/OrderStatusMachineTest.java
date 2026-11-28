package com.ministore.order;

import com.ministore.common.exception.ConflictException;
import com.ministore.common.exception.ResourceNotFoundException;
import com.ministore.order.domain.OrderStatus;
import com.ministore.order.domain.OrderTransition;
import com.ministore.order.service.OrderStatusService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The order state machine, TASK-093.
 *
 * The expected result is "an illegal transition returns 409 and writes no
 * history row". The 409 is not asserted here: ConflictException maps to 409 in
 * GlobalExceptionHandler, which CheckoutApiTest already demonstrates over HTTP
 * for the same exception class. The status-change ENDPOINT belongs to TASK-096,
 * which must guard it with a permission and write an audit record — building
 * half of that here to assert a status code would be worse than relying on the
 * mapping already proven.
 *
 * What IS asserted here is the harder half: that no history row survives a
 * rejected transition, over every illegal edge in the graph rather than a
 * sample.
 *
 * Orders are inserted directly rather than created through OrderWriter, because
 * the machine has to be tested from states the happy path cannot reach quickly —
 * there is no sequence of real requests that produces a SHIPPED order yet.
 */
@TestPropertySource(properties = {
    "spring.kafka.bootstrap-servers=localhost:1",
    "ministore.outbox.relay.enabled=false"
})
class OrderStatusMachineTest extends AbstractIntegrationTest {

    @Autowired private OrderStatusService statuses;

    // ------------------------------------------------------------ the whole graph

    /**
     * Every edge, legal and illegal, in one pass — 8 × 8 minus the diagonal.
     *
     * Table-driven rather than a test per edge: the point is that the graph in
     * OrderTransition and the behaviour of OrderStatusService cannot disagree,
     * and enumerating 56 pairs is the only way to assert that rather than
     * sample it. A hand-written test per edge would also have to be remembered
     * when a ninth status arrives.
     */
    @Test
    void everyIllegalEdgeIsRefusedAndEveryLegalEdgeSucceeds() {
        List<String> wrong = new ArrayList<>();

        for (OrderStatus from : OrderStatus.values()) {
            for (OrderStatus to : OrderStatus.values()) {
                if (from == to) {
                    continue;
                }

                UUID orderId = insertOrder(from);
                boolean allowed = OrderTransition.isAllowed(from, to);

                try {
                    statuses.transition(orderId, to, "graph sweep", null, "SYSTEM");
                    if (!allowed) {
                        wrong.add(from + " → " + to + " was accepted and should not be");
                    }
                } catch (ConflictException ex) {
                    if (allowed) {
                        wrong.add(from + " → " + to + " was refused and should not be");
                    }
                }
            }
        }

        assertThat(wrong).isEmpty();
    }

    /**
     * The expected result's second half, over every illegal edge rather than one.
     *
     * A guard that throws after writing would pass a single-case test whenever
     * the transaction happened to roll back; this asserts the row count stays at
     * zero across all of them.
     */
    @Test
    void noIllegalTransitionLeavesAHistoryRow() {
        for (OrderStatus from : OrderStatus.values()) {
            for (OrderStatus to : OrderStatus.values()) {
                if (from == to || OrderTransition.isAllowed(from, to)) {
                    continue;
                }

                UUID orderId = insertOrder(from);

                assertThatThrownBy(() -> statuses.transition(orderId, to, "nope", null, "SYSTEM"))
                    .isInstanceOf(ConflictException.class);

                assertThat(historyCount(orderId))
                    .as("%s → %s wrote a history row", from, to)
                    .isZero();
                assertThat(statusOf(orderId))
                    .as("%s → %s changed the status", from, to)
                    .isEqualTo(from.name());
            }
        }
    }

    // ------------------------------------------------------------- the happy path

    @Test
    void theFullLifecycleWalksAndRecordsOneRowPerStep() {
        UUID orderId = insertOrder(OrderStatus.PENDING);

        statuses.transition(orderId, OrderStatus.PAID, "PaymentSucceeded", null, "SYSTEM");
        statuses.transition(orderId, OrderStatus.CONFIRMED, "Order accepted", null, "SYSTEM");
        statuses.transition(orderId, OrderStatus.PROCESSING, "Picking", null, "internal-user-1");
        statuses.transition(orderId, OrderStatus.SHIPPED, "Dispatched", null, "internal-user-1");
        statuses.transition(orderId, OrderStatus.DELIVERED, "Signed for", null, "SYSTEM");

        assertThat(historyCount(orderId)).isEqualTo(5);
        assertThat(statusOf(orderId)).isEqualTo("DELIVERED");

        // In order, and each row's from matches the previous row's to — which is
        // what makes the timeline TASK-095 renders readable rather than a set.
        List<String> timeline = jdbc.queryForList("""
            SELECT coalesce(from_status, 'null') || '->' || to_status AS step
            FROM order_status_history WHERE order_id = ? ORDER BY created_at
            """, String.class, orderId);

        assertThat(timeline).containsExactly(
            "PENDING->PAID", "PAID->CONFIRMED", "CONFIRMED->PROCESSING",
            "PROCESSING->SHIPPED", "SHIPPED->DELIVERED");
    }

    // ------------------------------------------- a delivered order is final (TASK-207)

    /**
     * THE DEFECT TASK-207 CLOSED, proved through the service and the real
     * database rather than against the table in isolation.
     *
     * `DELIVERED -> PAID -> CANCELLED -> REFUNDED` used to be a legal walk, so
     * a parcel that had already arrived could be cancelled and refunded —
     * contradicting `distributed-transactions.md`'s "returns are a separate
     * business process, out of scope" and the rule the machine enforces one
     * step earlier at SHIPPED. `OrderTransitionTest` asserts the graph; this
     * asserts that the fix survives the round trip through `orders.delivered_at`,
     * which is the part a pure test cannot see.
     */
    @Test
    void aDeliveredOrderCannotBeCancelledAfterCashOnDeliverySettles() {
        UUID orderId = insertOrder(OrderStatus.PENDING);

        statuses.transition(orderId, OrderStatus.CONFIRMED, "COD accepted", null, "SYSTEM");
        statuses.transition(orderId, OrderStatus.PROCESSING, "Picking", null, "internal-user-1");
        statuses.transition(orderId, OrderStatus.SHIPPED, "Dispatched", null, "internal-user-1");
        statuses.transition(orderId, OrderStatus.DELIVERED, "Signed for", null, "SYSTEM");

        // The marker is written by the transition, not by a caller.
        assertThat(jdbc.queryForObject(
            "SELECT delivered_at FROM orders WHERE id = ?", java.sql.Timestamp.class, orderId))
            .as("delivered_at must be stamped when the order reaches DELIVERED")
            .isNotNull();

        // COD settles. This edge must survive the fix — it is why it exists.
        statuses.transition(orderId, OrderStatus.PAID, "Cash collected", null, "SYSTEM");
        assertThat(statusOf(orderId)).isEqualTo("PAID");

        // And now nothing follows, which is the whole point.
        for (OrderStatus to : List.of(OrderStatus.CANCELLED, OrderStatus.CONFIRMED,
                                      OrderStatus.REFUNDED, OrderStatus.PROCESSING)) {
            assertThatThrownBy(() -> statuses.transition(orderId, to, "should fail", null, "STAFF"))
                .as("PAID after delivery -> %s", to)
                .isInstanceOf(ConflictException.class);
        }

        assertThat(statusOf(orderId)).isEqualTo("PAID");
        // Five transitions, and not one of the four refusals wrote a row.
        assertThat(historyCount(orderId)).isEqualTo(5);
    }

    /**
     * The mirror: an order PAID without ever being delivered is unaffected.
     * Narrowing PAID unconditionally would have broken the ordinary path.
     */
    @Test
    void aPaidOrderThatWasNeverDeliveredCanStillBeCancelled() {
        UUID orderId = insertOrder(OrderStatus.PENDING);
        statuses.transition(orderId, OrderStatus.PAID, "PaymentSucceeded", null, "SYSTEM");

        assertThat(jdbc.queryForObject(
            "SELECT delivered_at FROM orders WHERE id = ?", java.sql.Timestamp.class, orderId))
            .isNull();

        statuses.transition(orderId, OrderStatus.CANCELLED, "Customer changed mind", null, "STAFF");
        assertThat(statusOf(orderId)).isEqualTo("CANCELLED");
    }

    /** COD: requires_online_capture is false, so there is nothing to capture. */
    @Test
    void codSkipsPaidAndGoesStraightToConfirmed() {
        UUID orderId = insertOrder(OrderStatus.PENDING);

        statuses.transition(orderId, OrderStatus.CONFIRMED, "COD — nothing to capture", null, "SYSTEM");

        assertThat(statusOf(orderId)).isEqualTo("CONFIRMED");
        assertThat(historyCount(orderId)).isEqualTo(1);
    }

    @Test
    void aHistoryRowRecordsFromToReasonAndActor() {
        UUID orderId = insertOrder(OrderStatus.PENDING);

        statuses.transition(orderId, OrderStatus.CANCELLED, "Customer changed their mind", null, "CUSTOMER");

        assertThat(jdbc.queryForObject(
            "SELECT from_status FROM order_status_history WHERE order_id = ?",
            String.class, orderId)).isEqualTo("PENDING");
        assertThat(jdbc.queryForObject(
            "SELECT to_status FROM order_status_history WHERE order_id = ?",
            String.class, orderId)).isEqualTo("CANCELLED");
        assertThat(jdbc.queryForObject(
            "SELECT reason FROM order_status_history WHERE order_id = ?",
            String.class, orderId)).isEqualTo("Customer changed their mind");
        assertThat(jdbc.queryForObject(
            "SELECT changed_by FROM order_status_history WHERE order_id = ?",
            String.class, orderId)).isEqualTo("CUSTOMER");
    }

    // ------------------------------------------------------------ redelivery

    /**
     * kafka-events.md: "Status transitions are guarded; PAID → PAID is a no-op."
     *
     * A no-op must not throw AND must not write a row. Throwing would make a
     * duplicate PaymentSucceeded look like a real inconsistency to TASK-099;
     * writing a row would put "PAID followed PAID" in a customer's tracking
     * timeline.
     */
    @Test
    void aRepeatedTransitionIsANoOpNotAnError() {
        UUID orderId = insertOrder(OrderStatus.PAID);

        statuses.transition(orderId, OrderStatus.PAID, "duplicate PaymentSucceeded", null, "SYSTEM");
        statuses.transition(orderId, OrderStatus.PAID, "duplicate PaymentSucceeded", null, "SYSTEM");

        assertThat(statusOf(orderId)).isEqualTo("PAID");
        assertThat(historyCount(orderId)).isZero();
    }

    /**
     * The distinction TASK-099 depends on: a duplicate is silent, but the same
     * event arriving against a status that cannot accept it is a real problem.
     */
    @Test
    void aPaymentEventAgainstAShippedOrderIsRefusedRatherThanIgnored() {
        UUID orderId = insertOrder(OrderStatus.SHIPPED);

        assertThatThrownBy(() -> statuses.transition(orderId, OrderStatus.PAID, "late", null, "SYSTEM"))
            .isInstanceOf(ConflictException.class);
    }

    // -------------------------------------------------- documented refusals

    /**
     * distributed-transactions.md: "Cancellation refused. Returns are a separate
     * business process, out of scope."
     */
    @ParameterizedTest
    @EnumSource(value = OrderStatus.class, names = {"SHIPPED", "DELIVERED"})
    void aDispatchedOrderCannotBeCancelled(OrderStatus from) {
        UUID orderId = insertOrder(from);

        assertThatThrownBy(() ->
            statuses.transition(orderId, OrderStatus.CANCELLED, "too late", null, "CUSTOMER"))
            .isInstanceOf(ConflictException.class);

        assertThat(historyCount(orderId)).isZero();
    }

    /**
     * CANCELLED is the only route to REFUNDED, so the history always records why
     * money went back rather than leaving a refund unexplained.
     */
    @ParameterizedTest
    @EnumSource(value = OrderStatus.class,
        names = {"PENDING", "PAID", "CONFIRMED", "PROCESSING", "SHIPPED", "DELIVERED"})
    void refundedIsReachableOnlyFromCancelled(OrderStatus from) {
        UUID orderId = insertOrder(from);

        assertThatThrownBy(() ->
            statuses.transition(orderId, OrderStatus.REFUNDED, "refund", null, "SYSTEM"))
            .isInstanceOf(ConflictException.class);
    }

    @Test
    void cancelledMayBecomeRefunded() {
        UUID orderId = insertOrder(OrderStatus.CANCELLED);

        statuses.transition(orderId, OrderStatus.REFUNDED, "PayPal refund settled", null, "SYSTEM");

        assertThat(statusOf(orderId)).isEqualTo("REFUNDED");
    }

    /**
     * REFUNDED alone, because TASK-103 made DELIVERED non-terminal.
     *
     * This test asserted both until Cash on Delivery needed a delivered order
     * to settle. The reasoning it encoded — "a delivered order is finished" —
     * held only while every payment was captured before fulfilment.
     */
    @ParameterizedTest
    @EnumSource(value = OrderStatus.class, names = {"REFUNDED"})
    void terminalStatusesAcceptNothing(OrderStatus terminal) {
        assertThat(OrderTransition.isTerminal(terminal)).isTrue();
        assertThat(OrderTransition.allowedFrom(terminal)).isEmpty();
    }

    /**
     * DELIVERED accepts PAID and nothing else — TASK-103.
     *
     * The single exception to "a delivered order is finished", and it exists
     * because Cash on Delivery inverts the premise the rest of this machine was
     * built on: the goods arrive before the money, so a COD order reaches
     * CONFIRMED with nothing captured and settles at the door.
     *
     * Asserting the set rather than just the one transition is the point. It is
     * what stops CANCELLED or REFUNDED being added here later — returns remain
     * the out-of-scope business process, and a refund still requires a
     * cancellation first so the history records why the money went back.
     */
    @Test
    void deliveredAcceptsOnlyPaid() {
        assertThat(OrderTransition.isTerminal(OrderStatus.DELIVERED)).isFalse();
        assertThat(OrderTransition.allowedFrom(OrderStatus.DELIVERED))
            .containsExactly(OrderStatus.PAID);
    }

    /** The 409's message carries the table, so a caller is not sent to the source. */
    @Test
    void theRefusalNamesWhatWouldHaveWorked() {
        UUID orderId = insertOrder(OrderStatus.PENDING);

        assertThatThrownBy(() ->
            statuses.transition(orderId, OrderStatus.DELIVERED, "no", null, "SYSTEM"))
            .isInstanceOf(ConflictException.class)
            .hasMessageContaining("PAID")
            .hasMessageContaining("CONFIRMED")
            .hasMessageContaining("CANCELLED");
    }

    /**
     * REFUNDED rather than DELIVERED, which this used before TASK-103 made
     * DELIVERED non-terminal. The test is about the WORDING of a refusal from a
     * status with no onward transitions, and REFUNDED is now the only such
     * status besides it.
     */
    @Test
    void aTerminalRefusalSaysSoRatherThanListingNothing() {
        UUID orderId = insertOrder(OrderStatus.REFUNDED);

        assertThatThrownBy(() ->
            statuses.transition(orderId, OrderStatus.PROCESSING, "no", null, "SYSTEM"))
            .isInstanceOf(ConflictException.class)
            .hasMessageContaining("final");
    }

    /**
     * And a refusal from DELIVERED now names PAID, because that is what would
     * work — the COD settlement TASK-103 added. Before it, this refusal said
     * "final".
     */
    @Test
    void aRefusalFromDeliveredNamesPaidAsTheOnlyAlternative() {
        UUID orderId = insertOrder(OrderStatus.DELIVERED);

        assertThatThrownBy(() ->
            statuses.transition(orderId, OrderStatus.PROCESSING, "no", null, "SYSTEM"))
            .isInstanceOf(ConflictException.class)
            .hasMessageContaining("PAID");
    }

    @Test
    void anUnknownOrderIsNotFound() {
        assertThatThrownBy(() ->
            statuses.transition(UUID.randomUUID(), OrderStatus.PAID, "x", null, "SYSTEM"))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    // ------------------------------------------------------------- the fixtures

    /**
     * Inserted directly, because the machine must be tested from states no
     * sequence of real requests reaches yet — nothing produces a SHIPPED order.
     *
     * Every NOT NULL column is supplied and the amounts satisfy ck_orders_total
     * (total = subtotal + shipping − discount), so a change to that constraint
     * breaks this fixture loudly rather than silently skewing the suite.
     */
    private UUID insertOrder(OrderStatus status) {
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
                    100.0000, 0.0000, 0.0000, 100.0000,
                    'Probe Recipient', '0900000000', '1 Probe Street',
                    'Probe Ward', 'Probe Province', 'Vietnam', now())
            """,
            id, "MS-TEST-" + suffix, "key-" + suffix, UUID.randomUUID(), status.name());

        return id;
    }

    private Integer historyCount(UUID orderId) {
        return jdbc.queryForObject(
            "SELECT count(*) FROM order_status_history WHERE order_id = ?", Integer.class, orderId);
    }

    private String statusOf(UUID orderId) {
        return jdbc.queryForObject(
            "SELECT status FROM orders WHERE id = ?", String.class, orderId);
    }
}
