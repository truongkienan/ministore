package com.ministore.order;

import com.ministore.order.event.InventoryEventListener;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The checkout saga — TASK-097.
 *
 * Driven through InventoryEventListener with JSON strings rather than by calling
 * CheckoutSaga directly, so the parsing and the guards are exercised too. What
 * this deliberately does NOT prove is the @KafkaListener wiring — topic name,
 * group id, deserialisers — which needs a broker; saying so is better than
 * implying a direct call proves delivery.
 *
 * order_saga_steps is cleaned between tests only BY CASCADE: AbstractIntegration
 * Test deletes orders, and V5's FK is ON DELETE CASCADE. Worth knowing, because a
 * future migration that dropped the cascade would make these tests inherit rows
 * from each other and fail in confusing ways.
 */
@TestPropertySource(properties = {
    "spring.kafka.bootstrap-servers=localhost:1",
    "ministore.outbox.relay.enabled=false"
})
class CheckoutSagaTest extends AbstractIntegrationTest {

    @Autowired private InventoryEventListener listener;

    private final UUID customer = UUID.randomUUID();

    // ===================================================================
    //  The COD happy path — the reachable half of the expected result
    // ===================================================================

    /**
     * THE test this class exists for first. Proves the entity maps to the table
     * at all, that the pessimistic lock's SQL is accepted by PostgreSQL, that the
     * count works, and that a COD order confirms.
     *
     * The lock in particular: lockById was first written with a `left join fetch`
     * and PostgreSQL refuses FOR UPDATE on the nullable side of an outer join.
     * Valid JPQL, clean bootstrap, runtime failure.
     */
    @Test
    void aSingleLineCodOrderConfirmsWhenItsStockIsReserved() {
        UUID orderId = insertOrder("COD", "PENDING");
        UUID variant = insertItem(orderId, "SKU-1");

        listener.onInventoryEvent(reserved(orderId, variant));

        assertThat(statusOf(orderId)).isEqualTo("CONFIRMED");
        assertThat(sagaSteps(orderId, "STOCK_RESERVE")).isEqualTo(1);
        assertThat(sagaSteps(orderId, "ORDER_CONFIRM")).isEqualTo(1);
    }

    /** Step 6's event, queued in the same transaction as the status change. */
    @Test
    void confirmingQueuesOrderConfirmedWithTheLinesForNotification() {
        UUID orderId = insertOrder("COD", "PENDING");
        UUID variant = insertItem(orderId, "SKU-1");

        listener.onInventoryEvent(reserved(orderId, variant));

        assertThat(jdbc.queryForObject("""
            SELECT count(*) FROM outbox_events WHERE event_type = 'OrderConfirmed'
            """, Integer.class)).isEqualTo(1);

        // Self-contained, so notification-service needs zero callbacks. The lines
        // are the part that would silently be empty if the JOIN FETCH were lost.
        assertThat(jdbc.queryForObject("""
            SELECT payload->>'customerEmail' FROM outbox_events
            WHERE event_type = 'OrderConfirmed'
            """, String.class)).isEqualTo("saga@example.invalid");
        assertThat(jdbc.queryForObject("""
            SELECT jsonb_array_length(payload->'items') FROM outbox_events
            WHERE event_type = 'OrderConfirmed'
            """, Integer.class)).isEqualTo(1);
    }

    // ===================================================================
    //  Counting — one event per variant, on separate partitions
    // ===================================================================

    /**
     * THE core of the concurrency design. inventory-service emits one
     * InventoryReserved per variant, so a three-line order must not confirm on
     * the first one.
     */
    @Test
    void aThreeLineOrderConfirmsOnlyAfterTheThirdReservation() {
        UUID orderId = insertOrder("COD", "PENDING");
        UUID a = insertItem(orderId, "SKU-A");
        UUID b = insertItem(orderId, "SKU-B");
        UUID c = insertItem(orderId, "SKU-C");

        listener.onInventoryEvent(reserved(orderId, a));
        assertThat(statusOf(orderId)).isEqualTo("PENDING");

        listener.onInventoryEvent(reserved(orderId, b));
        assertThat(statusOf(orderId)).isEqualTo("PENDING");

        listener.onInventoryEvent(reserved(orderId, c));
        assertThat(statusOf(orderId)).isEqualTo("CONFIRMED");
    }

    /**
     * THE SUBTLEST CASE IN THE TASK, and invisible until an order happens to
     * contain one.
     *
     * An order listing the same variant on two lines gets ONE
     * InventoryReserved, because inventory-service merges duplicate lines before
     * reserving — `lines.merge(variantId, quantity, Integer::sum)`. Counting
     * order_items ROWS would make this order expect two reservations, receive
     * one, and never confirm: it would sit at PENDING with its stock held until
     * the reservation timeout released it, with nothing in any log saying why.
     *
     * Both sides count DISTINCT variants, which is what makes this pass.
     */
    @Test
    void anOrderWithTheSameVariantTwiceConfirmsOnOneReservation() {
        UUID orderId = insertOrder("COD", "PENDING");
        UUID variant = UUID.randomUUID();
        insertItem(orderId, "SKU-DUP-1", variant);
        insertItem(orderId, "SKU-DUP-2", variant);

        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM order_items WHERE order_id = ?", Integer.class, orderId))
            .isEqualTo(2);

        listener.onInventoryEvent(reserved(orderId, variant));

        assertThat(statusOf(orderId)).isEqualTo("CONFIRMED");
    }

    // ===================================================================
    //  The PAYPAL divergence
    // ===================================================================

    /**
     * A PAYPAL order holds its stock and does NOT confirm — it waits for money
     * that payment-service cannot yet send, which is the honest state of Phase 9.
     *
     * This is the half of Change Log v9.9 that was right: for an online-capture
     * order, InventoryReserved advances no status.
     */
    @Test
    void aPaypalOrderRecordsTheReservationButStaysPending() {
        UUID orderId = insertOrder("PAYPAL", "PENDING");
        UUID variant = insertItem(orderId, "SKU-1");

        listener.onInventoryEvent(reserved(orderId, variant));

        assertThat(statusOf(orderId)).isEqualTo("PENDING");
        // The step IS recorded, which is the point of order_saga_steps: without
        // it this reservation would leave no trace anywhere, since no status
        // changed and nothing was published.
        assertThat(sagaSteps(orderId, "STOCK_RESERVE")).isEqualTo(1);
        assertThat(sagaSteps(orderId, "ORDER_CONFIRM")).isZero();
        assertThat(jdbc.queryForObject("""
            SELECT count(*) FROM outbox_events WHERE event_type = 'OrderConfirmed'
            """, Integer.class)).isZero();
    }

    // ===================================================================
    //  Idempotency
    // ===================================================================

    /**
     * At-least-once delivery means this happens. A second step row would inflate
     * the reserved count and could confirm an order whose stock is not held — the
     * failure mode uq_order_saga_steps_source_event exists to prevent.
     */
    @Test
    void aRedeliveredReservationIsRecordedOnce() {
        UUID orderId = insertOrder("COD", "PENDING");
        UUID variant = insertItem(orderId, "SKU-1");
        String event = reserved(orderId, variant);

        listener.onInventoryEvent(event);
        listener.onInventoryEvent(event);
        listener.onInventoryEvent(event);

        assertThat(sagaSteps(orderId, "STOCK_RESERVE")).isEqualTo(1);
        assertThat(statusOf(orderId)).isEqualTo("CONFIRMED");
        // And the order was confirmed once, not three times.
        assertThat(jdbc.queryForObject("""
            SELECT count(*) FROM order_status_history WHERE to_status = 'CONFIRMED'
            """, Integer.class)).isEqualTo(1);
    }

    /**
     * A redelivery AFTER the order is already confirmed must not throw.
     *
     * Same eventId, because that is what a Kafka redelivery IS — the same record
     * read again from the same offset.
     */
    @Test
    void aRedeliveryAfterConfirmationIsHarmless() {
        UUID orderId = insertOrder("COD", "PENDING");
        UUID a = insertItem(orderId, "SKU-A");
        UUID b = insertItem(orderId, "SKU-B");

        String firstLine = reserved(orderId, a);
        listener.onInventoryEvent(firstLine);
        listener.onInventoryEvent(reserved(orderId, b));
        assertThat(statusOf(orderId)).isEqualTo("CONFIRMED");

        listener.onInventoryEvent(firstLine);

        assertThat(statusOf(orderId)).isEqualTo("CONFIRMED");
        assertThat(sagaSteps(orderId, "STOCK_RESERVE")).isEqualTo(2);
    }

    /**
     * THE CASE THAT CAUGHT A DEFECT, and it is not the same as a redelivery.
     *
     * The same (order, variant) reserved again under a DIFFERENT eventId — a
     * replay, or a producer re-emitting. uq_order_saga_steps_source_event cannot
     * see it, because the event id genuinely differs, so this reaches
     * uq_order_saga_steps_order_step_variant instead.
     *
     * The index always refused it; the saga used to let the violation propagate,
     * which marks the transaction rollback-only and fails the whole consume —
     * turning a harmless duplicate into a lost event. Now a second pre-check
     * catches it under the order lock and skips cleanly.
     */
    @Test
    void theSameVariantReservedUnderADifferentEventIdIsSkippedNotFatal() {
        UUID orderId = insertOrder("COD", "PENDING");
        UUID a = insertItem(orderId, "SKU-A");
        UUID b = insertItem(orderId, "SKU-B");

        listener.onInventoryEvent(reserved(orderId, a));
        listener.onInventoryEvent(reserved(orderId, b));
        assertThat(statusOf(orderId)).isEqualTo("CONFIRMED");

        // A different event id for a reservation already on file.
        listener.onInventoryEvent(reserved(orderId, a));

        assertThat(statusOf(orderId)).isEqualTo("CONFIRMED");
        assertThat(sagaSteps(orderId, "STOCK_RESERVE")).isEqualTo(2);
        assertThat(sagaSteps(orderId, "ORDER_CONFIRM")).isEqualTo(1);
    }

    // ===================================================================
    //  Concurrency — the reason lockById exists
    // ===================================================================

    /**
     * THE TEST THE PESSIMISTIC LOCK EXISTS FOR, and the only one here that uses
     * real threads.
     *
     * inventory-events has 3 partitions keyed by variantId, so a five-line
     * order's reservations are delivered by up to three consumer threads at the
     * same time. Every earlier test in this class delivers them sequentially,
     * which is the easy case and not the real one.
     *
     * Two distinct failures are possible without the lock, and this asserts
     * against both:
     *
     *   LOST UPDATE — each thread inserts its row and counts under READ
     *   COMMITTED, seeing only rows committed before it started. Every thread can
     *   see fewer than five and NOBODY confirms. The order sits at PENDING with
     *   its stock held until the reservation timeout releases it, and no log line
     *   anywhere says why. This is the likelier failure and the nastier one,
     *   because nothing errors.
     *
     *   DOUBLE CONFIRM — two threads both see five and both run the confirm
     *   block, producing two OrderConfirmed events and two confirmation emails
     *   for one order. OrderTransition.isNoOp absorbs the status half, so this
     *   would show up only as the duplicate event.
     *
     * The lock makes the decision serial per order, so exactly one thread sees
     * the fifth row and confirms. Asserting counts of exactly one is what
     * distinguishes a working lock from a lucky schedule.
     */
    @Test
    void concurrentReservationsConfirmTheOrderExactlyOnce() throws Exception {
        int lines = 5;
        UUID orderId = insertOrder("COD", "PENDING");

        List<UUID> variants = new ArrayList<>();
        for (int i = 0; i < lines; i++) {
            variants.add(insertItem(orderId, "SKU-" + i));
        }

        deliverSimultaneously(variants.stream().map(v -> reserved(orderId, v)).toList());

        assertThat(statusOf(orderId)).isEqualTo("CONFIRMED");
        assertThat(sagaSteps(orderId, "STOCK_RESERVE")).isEqualTo(lines);

        // Exactly once, each of these. More than one means a double confirm;
        // zero means the lost update.
        assertThat(sagaSteps(orderId, "ORDER_CONFIRM")).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
            SELECT count(*) FROM outbox_events WHERE event_type = 'OrderConfirmed'
            """, Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
            SELECT count(*) FROM order_status_history WHERE to_status = 'CONFIRMED'
            """, Integer.class)).isEqualTo(1);
    }

    /**
     * The same event delivered by several threads at once — a rebalance
     * replaying an offset to more than one consumer.
     *
     * The eventId pre-check is only safe because it runs under the order lock;
     * without it two threads would both find nothing, both insert, and one would
     * die on uq_order_saga_steps_source_event. This asserts the row count rather
     * than the absence of an exception, because the exception would be swallowed
     * into a failed consume and the symptom is the extra row.
     */
    @Test
    void theSameEventDeliveredConcurrentlyIsRecordedOnce() throws Exception {
        UUID orderId = insertOrder("COD", "PENDING");
        UUID variant = insertItem(orderId, "SKU-1");
        String event = reserved(orderId, variant);

        deliverSimultaneously(List.of(event, event, event, event, event));

        assertThat(sagaSteps(orderId, "STOCK_RESERVE")).isEqualTo(1);
        assertThat(sagaSteps(orderId, "ORDER_CONFIRM")).isEqualTo(1);
        assertThat(statusOf(orderId)).isEqualTo("CONFIRMED");
    }

    /**
     * Different orders must NOT serialise against each other. The lock is per
     * order row, and a lock that blocked unrelated orders would turn the saga
     * into a single-threaded queue.
     *
     * Asserts the outcome rather than a duration — a timing assertion would be
     * flaky on a loaded machine and would not actually prove the granularity.
     */
    @Test
    void reservationsForDifferentOrdersDoNotBlockEachOther() throws Exception {
        List<UUID> orderIds = new ArrayList<>();
        List<String> events = new ArrayList<>();

        for (int i = 0; i < 6; i++) {
            UUID orderId = insertOrder("COD", "PENDING");
            orderIds.add(orderId);
            events.add(reserved(orderId, insertItem(orderId, "SKU-" + i)));
        }

        deliverSimultaneously(events);

        for (UUID orderId : orderIds) {
            assertThat(statusOf(orderId)).isEqualTo("CONFIRMED");
        }
        assertThat(jdbc.queryForObject("""
            SELECT count(*) FROM outbox_events WHERE event_type = 'OrderConfirmed'
            """, Integer.class)).isEqualTo(6);
    }

    /**
     * Releases every delivery at once from its own thread, so they genuinely
     * contend rather than merely being submitted together.
     *
     * Any exception on any thread fails the test. A saga that threw here would
     * in production mean a failed consume and a redelivery, which is survivable
     * — but it would also mean the lock is not doing its job, and that is not.
     */
    private void deliverSimultaneously(List<String> events) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(events.size());
        CountDownLatch startGate = new CountDownLatch(1);
        List<Throwable> failures = Collections.synchronizedList(new ArrayList<>());

        try {
            List<Future<?>> futures = new ArrayList<>();
            for (String event : events) {
                futures.add(pool.submit(() -> {
                    try {
                        startGate.await();
                        listener.onInventoryEvent(event);
                    } catch (Throwable t) {
                        failures.add(t);
                    }
                }));
            }

            startGate.countDown();
            for (Future<?> future : futures) {
                future.get(30, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(failures).as("exceptions thrown on delivery threads").isEmpty();
    }

    // ===================================================================
    //  The failure path
    // ===================================================================

    /**
     * Step 3's failure. The compensation is "none — the reservation never
     * happened", which is literally true: StockMovementExecutor validates every
     * line before touching stock and emits the failure from the first pass.
     */
    @Test
    void aFailedReservationCancelsTheOrder() {
        UUID orderId = insertOrder("COD", "PENDING");
        UUID variant = insertItem(orderId, "SKU-1");

        listener.onInventoryEvent(reservationFailed(orderId, variant));

        assertThat(statusOf(orderId)).isEqualTo("CANCELLED");
        assertThat(jdbc.queryForObject("""
            SELECT outcome FROM order_saga_steps WHERE step = 'STOCK_RESERVE'
            """, String.class)).isEqualTo("FAILED");
    }

    /**
     * The saga's own cancellation publishes OrderCancelled — TASK-098.
     *
     * Nothing is held on this path, since StockMovementExecutor emits the
     * failure before touching stock, so inventory's release will find no open
     * holds. The event goes out anyway: "a cancelled order always emits exactly
     * one OrderCancelled" is a simpler rule than one with an exception in it,
     * and payment-service needs it in Phase 10.
     */
    @Test
    void aFailedReservationPublishesOrderCancelled() {
        UUID orderId = insertOrder("COD", "PENDING");
        UUID variant = insertItem(orderId, "SKU-1");

        listener.onInventoryEvent(reservationFailed(orderId, variant));

        assertThat(jdbc.queryForObject("""
            SELECT count(*) FROM outbox_events WHERE event_type = 'OrderCancelled'
            """, Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
            SELECT payload->>'reason' FROM outbox_events WHERE event_type = 'OrderCancelled'
            """, String.class)).isEqualTo("INSUFFICIENT_STOCK");
        assertThat(jdbc.queryForObject("""
            SELECT payload->>'cancelledBy' FROM outbox_events WHERE event_type = 'OrderCancelled'
            """, String.class)).isEqualTo("SYSTEM");
    }

    /**
     * THE PRIVACY ASSERTION on this path. The cancellation reason reaches the
     * customer's tracking timeline verbatim, so it must not carry variant ids,
     * warehouse ids or stock figures — facts about our operation that mean
     * nothing to the person who ordered. The internal note carries those.
     */
    @Test
    void theCustomerFacingReasonCarriesNoStockInternals() {
        UUID orderId = insertOrder("COD", "PENDING");
        UUID variant = insertItem(orderId, "SKU-1");

        listener.onInventoryEvent(reservationFailed(orderId, variant));

        String reason = jdbc.queryForObject("""
            SELECT reason FROM order_status_history WHERE to_status = 'CANCELLED'
            """, String.class);
        String note = jdbc.queryForObject("""
            SELECT internal_note FROM order_status_history WHERE to_status = 'CANCELLED'
            """, String.class);

        assertThat(reason).doesNotContain(variant.toString())
            .doesNotContain("INSUFFICIENT_STOCK");
        assertThat(note).contains(variant.toString()).contains("INSUFFICIENT_STOCK");
    }

    // ===================================================================
    //  Guards
    // ===================================================================

    /**
     * UNPARSEABLE INPUT THROWS, as of TASK-203, and the change of contract is
     * the point.
     *
     * This test previously asserted the opposite — that a malformed event was
     * skipped — and that was right while no dead-letter topic existed: dropping
     * it kept the partition moving, where retrying forever would have stalled
     * every reservation behind it. Now the throw is how the record reaches
     * inventory-events.dlt, where it can be read. The shared
     * DefaultErrorHandler classifies JacksonException as non-retryable, so it is
     * parked immediately with no retries.
     *
     * Asserted against Jackson's BASE type, because the exact subclass depends
     * on how the input is malformed — a bad token is a StreamReadException, a
     * type mismatch a DatabindException — and the error handler is configured
     * against the base for the same reason.
     */
    @Test
    void unparseableEventsThrowSoTheErrorHandlerCanParkThem() {
        org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> listener.onInventoryEvent("not json at all"))
            .isInstanceOf(tools.jackson.core.JacksonException.class);

        // AN EMPTY OBJECT IS ALSO UNMAPPABLE, which is not obvious and was
        // found by this test rather than reasoned about. InventoryEventEnvelope
        // declares `int schemaVersion`, a primitive, and Jackson 3 refuses to
        // map a missing value into one — "Cannot map `null` into type `int`".
        //
        // Parking it is the right answer rather than an accident of the mapping:
        // kafka-events.md documents schemaVersion as part of EVERY envelope, so
        // a message without one fails the contract and is worth a human's
        // attention. Every producer in this project sets it, so this fires only
        // for something genuinely wrong.
        org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> listener.onInventoryEvent("{}"))
            .isInstanceOf(tools.jackson.core.JacksonException.class);

        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM order_saga_steps", Integer.class)).isZero();
    }

    /**
     * A WELL-FORMED message this consumer has no rule for is SKIPPED, not
     * parked — and keeping these two cases apart is what stops the DLT becoming
     * a list of things that were never faults.
     *
     * Every event here parses cleanly. InventoryUpdated genuinely belongs on
     * this topic and genuinely is not part of the saga; an envelope with no
     * eventType or no eventId is a producer bug, but a DLT entry would imply
     * this consumer failed, and it did not.
     */
    @Test
    void wellFormedEventsWithNoRuleHereAreSkippedRatherThanParked() {
        // Every event here carries schemaVersion, so every one MAPS cleanly and
        // reaches the guards. Omitting it would make these parse failures
        // instead, which is the distinction the test above covers.

        // No order id — which is also every InventoryUpdated event, so a normal
        // case rather than only a malformed one.
        listener.onInventoryEvent("""
            {"eventId":"%s","eventType":"InventoryUpdated","schemaVersion":1,
             "payload":{"variantId":"%s"}}
            """.formatted(UUID.randomUUID(), UUID.randomUUID()));
        // No eventId, so nothing to deduplicate against.
        listener.onInventoryEvent("""
            {"eventType":"InventoryReserved","schemaVersion":1,
             "payload":{"orderId":"%s","variantId":"%s"}}
            """.formatted(UUID.randomUUID(), UUID.randomUUID()));
        // Parses, but names an event type this consumer has no rule for.
        listener.onInventoryEvent("""
            {"eventId":"%s","eventType":"SomethingElse","schemaVersion":1,
             "payload":{"orderId":"%s","variantId":"%s"}}
            """.formatted(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID()));

        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM order_saga_steps", Integer.class)).isZero();
    }

    /** An event for an order this service does not have is consumed, not retried. */
    @Test
    void aReservationForAnUnknownOrderIsIgnored() {
        listener.onInventoryEvent(reserved(UUID.randomUUID(), UUID.randomUUID()));

        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM order_saga_steps", Integer.class)).isZero();
    }

    // ===================================================================
    //  Recording
    // ===================================================================

    /**
     * occurred_at is the EVENT's time, created_at is ours. TASK-096 Stage B's
     * AuditLog stamped one timestamp unconditionally and would have made every
     * consumed row read as if it happened at catch-up time.
     */
    @Test
    void occurredAtIsTheEventsTimeNotTheConsumptionTime() {
        UUID orderId = insertOrder("COD", "PENDING");
        UUID variant = insertItem(orderId, "SKU-1");
        Instant threeHoursAgo = Instant.now().minus(3, ChronoUnit.HOURS);

        listener.onInventoryEvent(reserved(orderId, variant, threeHoursAgo));

        Instant occurred = jdbc.queryForObject("""
            SELECT occurred_at FROM order_saga_steps WHERE step = 'STOCK_RESERVE'
            """, Instant.class);
        Instant created = jdbc.queryForObject("""
            SELECT created_at FROM order_saga_steps WHERE step = 'STOCK_RESERVE'
            """, Instant.class);

        assertThat(occurred).isCloseTo(threeHoursAgo,
            org.assertj.core.api.Assertions.within(2, ChronoUnit.SECONDS));
        assertThat(created).isAfter(occurred.plus(2, ChronoUnit.HOURS));
    }

    /** detail is a queryable JSON object, not an escaped string. */
    @Test
    void theDetailIsQueryableJson() {
        UUID orderId = insertOrder("COD", "PENDING");
        UUID variant = insertItem(orderId, "SKU-1");

        listener.onInventoryEvent(reserved(orderId, variant));

        assertThat(jdbc.queryForObject("""
            SELECT detail->>'quantity' FROM order_saga_steps WHERE step = 'STOCK_RESERVE'
            """, String.class)).isEqualTo("2");
    }

    // ===================================================================
    //  Fixtures
    // ===================================================================

    private String statusOf(UUID orderId) {
        return jdbc.queryForObject("SELECT status FROM orders WHERE id = ?",
            String.class, orderId);
    }

    private Integer sagaSteps(UUID orderId, String step) {
        return jdbc.queryForObject(
            "SELECT count(*) FROM order_saga_steps WHERE order_id = ? AND step = ?",
            Integer.class, orderId, step);
    }

    private String reserved(UUID orderId, UUID variantId) {
        return reserved(orderId, variantId, Instant.now());
    }

    /** Shaped as kafka-events.md documents InventoryReserved. */
    private String reserved(UUID orderId, UUID variantId, Instant occurredAt) {
        return """
            {"eventId":"%s","eventType":"InventoryReserved","schemaVersion":1,
             "occurredAt":"%s","aggregateType":"Inventory","aggregateId":"%s",
             "correlationId":"saga-test",
             "payload":{"orderId":"%s","variantId":"%s","warehouseId":"%s",
                        "quantity":2,"reservedAt":"%s"}}
            """.formatted(UUID.randomUUID(), occurredAt, variantId,
            orderId, variantId, UUID.randomUUID(), occurredAt);
    }

    private String reservationFailed(UUID orderId, UUID variantId) {
        return """
            {"eventId":"%s","eventType":"InventoryReservationFailed","schemaVersion":1,
             "occurredAt":"%s","aggregateType":"Inventory","aggregateId":"%s",
             "correlationId":"saga-test",
             "payload":{"orderId":"%s","variantId":"%s","requested":3,"available":1,
                        "reason":"INSUFFICIENT_STOCK"}}
            """.formatted(UUID.randomUUID(), Instant.now(), variantId, orderId, variantId);
    }

    private UUID insertOrder(String paymentMethod, String status) {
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
            VALUES (?, ?, ?, ?, 'saga@example.invalid', 'Saga Customer', ?, ?, 'VND',
                    125.0000, 0.0000, 0.0000, 125.0000,
                    'Saga Recipient', '0900000000', '1 Saga Street',
                    'Saga Ward', 'Saga Province', 'Vietnam', now())
            """,
            id, "MS-S-" + suffix, "key-" + suffix, customer, status, paymentMethod);

        return id;
    }

    private UUID insertItem(UUID orderId, String sku) {
        return insertItem(orderId, sku, UUID.randomUUID());
    }

    private UUID insertItem(UUID orderId, String sku, UUID variantId) {
        jdbc.update("""
            INSERT INTO order_items (
                id, order_id, variant_id, product_id, sku, product_name,
                variant_name, unit_code, unit_price, quantity, line_total)
            VALUES (?, ?, ?, ?, ?, 'Saga Product', '500g', 'kg', ?, ?, ?)
            """,
            UUID.randomUUID(), orderId, variantId, UUID.randomUUID(),
            sku, new BigDecimal("50.0000"), 1, new BigDecimal("50.0000"));

        return variantId;
    }
}
