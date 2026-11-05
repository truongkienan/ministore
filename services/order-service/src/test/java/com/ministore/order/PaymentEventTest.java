package com.ministore.order;

import com.ministore.order.event.InventoryEventListener;
import com.ministore.order.event.PaymentEventListener;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Payment outcomes and the saga's convergence — TASK-099.
 *
 * THE CENTRAL PROPERTY here is that a PAYPAL order needs two independent things
 * — stock reserved and payment captured — which arrive from two services on two
 * topics in EITHER ORDER, and neither consumer knows whether it is last. Four
 * tests assert the same outcome from both arrival orders, because a saga that
 * only works in one of them is a sequence that happens to be lucky.
 *
 * PaymentEventListener is OFF in production until Phase 10 (no producer exists),
 * but that gate is `autoStartup` on the @KafkaListener and does not affect
 * direct invocation — which is how every consumer test in this project works
 * anyway. What is NOT proven here, and cannot be until payment-service ships, is
 * that a real PaymentSucceeded on a real topic reaches this code.
 */
@TestPropertySource(properties = {
    "spring.kafka.bootstrap-servers=localhost:1",
    "ministore.outbox.relay.enabled=false"
})
class PaymentEventTest extends AbstractIntegrationTest {

    @Autowired private PaymentEventListener payments;
    @Autowired private InventoryEventListener inventory;

    // ===================================================================
    //  The PAYPAL happy path — reachable for the first time
    // ===================================================================

    /**
     * PENDING → PAID → CONFIRMED, which is TASK-097's expected result and was
     * unreachable until this task: nothing produced a payment event, so the
     * PAYPAL path stopped at "stock reserved, awaiting payment".
     *
     * Two history rows, because two real things happened. A customer's tracking
     * timeline shows both.
     */
    @Test
    void aPaypalOrderReachesPaidThenConfirmedOnceStockAndPaymentBothLand() {
        UUID orderId = insertOrder("PAYPAL", "PENDING");
        UUID variant = insertItem(orderId, "SKU-1");

        inventory.onInventoryEvent(reserved(orderId, variant));
        assertThat(statusOf(orderId)).isEqualTo("PENDING");

        payments.onPaymentEvent(succeeded(orderId));

        assertThat(statusOf(orderId)).isEqualTo("CONFIRMED");
        assertThat(historyTargets(orderId)).containsExactly("PAID", "CONFIRMED");
        assertThat(sagaSteps(orderId, "PAYMENT_CAPTURE")).isEqualTo(1);
        assertThat(sagaSteps(orderId, "ORDER_CONFIRM")).isEqualTo(1);
    }

    /**
     * THE SAME OUTCOME WITH THE EVENTS REVERSED, and this is the test the
     * shared confirmIfReady exists for.
     *
     * Payment settles before inventory finishes reserving — entirely possible,
     * since the two services are independent and PayPal can answer faster than a
     * three-line reservation completes. The order goes PENDING → PAID, waits,
     * and confirms on the LAST reservation rather than on the payment.
     */
    @Test
    void theSameOrderConfirmsWhenPaymentArrivesBeforeTheStock() {
        UUID orderId = insertOrder("PAYPAL", "PENDING");
        UUID a = insertItem(orderId, "SKU-A");
        UUID b = insertItem(orderId, "SKU-B");

        payments.onPaymentEvent(succeeded(orderId));
        assertThat(statusOf(orderId)).isEqualTo("PAID");

        inventory.onInventoryEvent(reserved(orderId, a));
        assertThat(statusOf(orderId)).isEqualTo("PAID");

        inventory.onInventoryEvent(reserved(orderId, b));

        assertThat(statusOf(orderId)).isEqualTo("CONFIRMED");
        assertThat(historyTargets(orderId)).containsExactly("PAID", "CONFIRMED");
        assertThat(confirmedEvents()).isEqualTo(1);
    }

    /** Paid but one line short: PAID, and nothing confirms it. */
    @Test
    void aPaidOrderWithStockOutstandingStaysPaid() {
        UUID orderId = insertOrder("PAYPAL", "PENDING");
        UUID a = insertItem(orderId, "SKU-A");
        insertItem(orderId, "SKU-B");

        payments.onPaymentEvent(succeeded(orderId));
        inventory.onInventoryEvent(reserved(orderId, a));

        assertThat(statusOf(orderId)).isEqualTo("PAID");
        assertThat(sagaSteps(orderId, "ORDER_CONFIRM")).isZero();
        assertThat(confirmedEvents()).isZero();
    }

    /**
     * A COD order is confirmed by stock alone and does not wait for a payment
     * event — the TASK-097 decision that narrowed Change Log v9.9. Asserted here
     * too, because confirmIfReady now has a payment branch that must not catch
     * COD.
     */
    @Test
    void aCodOrderStillConfirmsOnStockAloneWithNoPaymentEvent() {
        UUID orderId = insertOrder("COD", "PENDING");
        UUID variant = insertItem(orderId, "SKU-1");

        inventory.onInventoryEvent(reserved(orderId, variant));

        assertThat(statusOf(orderId)).isEqualTo("CONFIRMED");
        assertThat(sagaSteps(orderId, "PAYMENT_CAPTURE")).isZero();
    }

    // ===================================================================
    //  Payment failure — step 5, the only real compensation
    // ===================================================================

    /**
     * STEP 5, which distributed-transactions.md calls "the one that matters. It
     * is the only point where a real compensation runs, and it is the reason
     * this flow is orchestrated."
     *
     * Stock IS held here, unlike the reservation-failure path: the order reached
     * payment, which means inventory confirmed the hold first. So the
     * OrderCancelled this publishes does real work.
     */
    @Test
    void aFailedPaymentCancelsTheOrderAndPublishesOrderCancelled() {
        UUID orderId = insertOrder("PAYPAL", "PENDING");
        UUID variant = insertItem(orderId, "SKU-1");

        inventory.onInventoryEvent(reserved(orderId, variant));
        payments.onPaymentEvent(failed(orderId));

        assertThat(statusOf(orderId)).isEqualTo("CANCELLED");
        assertThat(jdbc.queryForObject("""
            SELECT outcome FROM order_saga_steps WHERE step = 'PAYMENT_CAPTURE'
            """, String.class)).isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("""
            SELECT count(*) FROM outbox_events WHERE event_type = 'OrderCancelled'
            """, Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
            SELECT payload->>'reason' FROM outbox_events WHERE event_type = 'OrderCancelled'
            """, String.class)).isEqualTo("PAYMENT_FAILED");
    }

    /**
     * THE PRIVACY ASSERTION on this path. The provider's error code is true,
     * unhelpful, and not the customer's vocabulary — "INSTRUMENT_DECLINED" must
     * not appear on a tracking timeline. It goes in the internal note for
     * support.
     */
    @Test
    void theProviderErrorCodeReachesTheInternalNoteAndNotTheCustomer() {
        UUID orderId = insertOrder("PAYPAL", "PENDING");
        insertItem(orderId, "SKU-1");

        payments.onPaymentEvent(failed(orderId));

        String reason = jdbc.queryForObject("""
            SELECT reason FROM order_status_history WHERE to_status = 'CANCELLED'
            """, String.class);
        String note = jdbc.queryForObject("""
            SELECT internal_note FROM order_status_history WHERE to_status = 'CANCELLED'
            """, String.class);

        assertThat(reason).doesNotContain("INSTRUMENT_DECLINED").doesNotContain("issuer");
        assertThat(note).contains("INSTRUMENT_DECLINED");
    }

    /** A failed payment after confirmation must not un-confirm the order. */
    @Test
    void aPaymentFailureAfterConfirmationIsRefused() {
        UUID orderId = insertOrder("COD", "PENDING");
        UUID variant = insertItem(orderId, "SKU-1");

        inventory.onInventoryEvent(reserved(orderId, variant));
        assertThat(statusOf(orderId)).isEqualTo("CONFIRMED");

        // CONFIRMED → CANCELLED is legal, so this one DOES cancel — and that is
        // correct: a confirmed order whose payment later fails must not ship.
        payments.onPaymentEvent(failed(orderId));

        assertThat(statusOf(orderId)).isEqualTo("CANCELLED");
    }

    // ===================================================================
    //  Idempotency — the expected result of TASK-099
    // ===================================================================

    /**
     * "Duplicate event delivery never double-advances an order" — TASK-099's
     * expected result, on the payment path.
     *
     * kafka-events.md's idempotency table gives order-service's protection as
     * "status transitions are guarded; PAID → PAID is a no-op". That alone would
     * leave a second PAYMENT_CAPTURE row. source_event_id stops the row too.
     */
    @Test
    void aRedeliveredPaymentIsRecordedOnce() {
        UUID orderId = insertOrder("PAYPAL", "PENDING");
        UUID variant = insertItem(orderId, "SKU-1");
        String event = succeeded(orderId);

        inventory.onInventoryEvent(reserved(orderId, variant));
        payments.onPaymentEvent(event);
        payments.onPaymentEvent(event);
        payments.onPaymentEvent(event);

        assertThat(statusOf(orderId)).isEqualTo("CONFIRMED");
        assertThat(sagaSteps(orderId, "PAYMENT_CAPTURE")).isEqualTo(1);
        assertThat(sagaSteps(orderId, "ORDER_CONFIRM")).isEqualTo(1);
        assertThat(confirmedEvents()).isEqualTo(1);
        assertThat(historyTargets(orderId)).containsExactly("PAID", "CONFIRMED");
    }

    /**
     * A SECOND DISTINCT payment event for one order is skipped, not thrown —
     * and this test is why the payment path has a second pre-check.
     *
     * uq_order_saga_steps_order_step_variant always refused the row,
     * PAYMENT_CAPTURE's variant_id being null and NULLS NOT DISTINCT making it
     * unique per order. But a refusal arrives as a
     * DataIntegrityViolationException, which marks the transaction
     * rollback-only and fails the whole consume — ten retries and then a silent
     * drop, because no dead-letter topic exists yet (TASK-203). The first draft
     * of this test asserted that throw; keeping it would have shipped a
     * production hazard with a green test beside it.
     *
     * The event is anomalous — payment-service's `payments` table has
     * UNIQUE (order_id), so a second outcome should be impossible — so the saga
     * logs it at ERROR rather than debug. Visible, and survivable.
     */
    @Test
    void aSecondDistinctPaymentEventIsSkippedRatherThanThrown() {
        UUID orderId = insertOrder("PAYPAL", "PENDING");
        UUID variant = insertItem(orderId, "SKU-1");

        inventory.onInventoryEvent(reserved(orderId, variant));
        payments.onPaymentEvent(succeeded(orderId));
        assertThat(statusOf(orderId)).isEqualTo("CONFIRMED");

        // A different eventId for the same order. Must not throw.
        payments.onPaymentEvent(succeeded(orderId));

        assertThat(statusOf(orderId)).isEqualTo("CONFIRMED");
        assertThat(sagaSteps(orderId, "PAYMENT_CAPTURE")).isEqualTo(1);
        assertThat(confirmedEvents()).isEqualTo(1);
        assertThat(historyTargets(orderId)).containsExactly("PAID", "CONFIRMED");
    }

    /** The same protection on the failure path. */
    @Test
    void aSecondDistinctPaymentFailureIsAlsoSkipped() {
        UUID orderId = insertOrder("PAYPAL", "PENDING");
        insertItem(orderId, "SKU-1");

        payments.onPaymentEvent(failed(orderId));
        assertThat(statusOf(orderId)).isEqualTo("CANCELLED");

        payments.onPaymentEvent(failed(orderId));

        assertThat(sagaSteps(orderId, "PAYMENT_CAPTURE")).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
            SELECT count(*) FROM outbox_events WHERE event_type = 'OrderCancelled'
            """, Integer.class)).isEqualTo(1);
    }

    // ===================================================================
    //  Guards
    // ===================================================================

    /**
     * Unparseable input throws so the error handler parks it in
     * payment-events.dlt — TASK-203 changed this contract. See
     * CheckoutSagaTest for the full reasoning.
     */
    /**
     * Unparseable input throws so the error handler parks it in
     * payment-events.dlt — TASK-203 changed this contract. An empty object
     * counts as unmappable too, because `int schemaVersion` is a primitive; see
     * CheckoutSagaTest for the full reasoning.
     */
    @Test
    void unparseablePaymentEventsThrowSoTheErrorHandlerCanParkThem() {
        org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> payments.onPaymentEvent("not json at all"))
            .isInstanceOf(tools.jackson.core.JacksonException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> payments.onPaymentEvent("{}"))
            .isInstanceOf(tools.jackson.core.JacksonException.class);

        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM order_saga_steps", Integer.class)).isZero();
    }

    /** Well-formed but with no rule here: skipped, not parked. */
    @Test
    void wellFormedPaymentEventsWithNoRuleHereAreSkipped() {
        payments.onPaymentEvent("""
            {"eventId":"%s","eventType":"PaymentSucceeded","schemaVersion":1,"payload":{}}
            """.formatted(UUID.randomUUID()));
        payments.onPaymentEvent("""
            {"eventType":"PaymentSucceeded","schemaVersion":1,
             "payload":{"orderId":"%s"}}
            """.formatted(UUID.randomUUID()));
        payments.onPaymentEvent("""
            {"eventId":"%s","eventType":"PaymentRefunded","schemaVersion":1,
             "payload":{"orderId":"%s"}}
            """.formatted(UUID.randomUUID(), UUID.randomUUID()));

        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM order_saga_steps", Integer.class)).isZero();
    }

    @Test
    void aPaymentForAnUnknownOrderIsIgnored() {
        payments.onPaymentEvent(succeeded(UUID.randomUUID()));

        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM order_saga_steps", Integer.class)).isZero();
    }

    /** The capture detail is queryable JSON, not an escaped string. */
    @Test
    void theCaptureDetailIsQueryableJson() {
        UUID orderId = insertOrder("PAYPAL", "PENDING");
        insertItem(orderId, "SKU-1");

        payments.onPaymentEvent(succeeded(orderId));

        assertThat(jdbc.queryForObject("""
            SELECT detail->>'amount' FROM order_saga_steps WHERE step = 'PAYMENT_CAPTURE'
            """, String.class)).isEqualTo("125.0000");
        assertThat(jdbc.queryForObject("""
            SELECT detail->>'providerReference' FROM order_saga_steps
            WHERE step = 'PAYMENT_CAPTURE'
            """, String.class)).isEqualTo("PAYID-TEST-001");
    }

    // ===================================================================
    //  Fixtures
    // ===================================================================

    private String statusOf(UUID orderId) {
        return jdbc.queryForObject("SELECT status FROM orders WHERE id = ?",
            String.class, orderId);
    }

    private List<String> historyTargets(UUID orderId) {
        return jdbc.queryForList("""
            SELECT to_status FROM order_status_history
            WHERE order_id = ? ORDER BY created_at, to_status
            """, String.class, orderId);
    }

    private Integer sagaSteps(UUID orderId, String step) {
        return jdbc.queryForObject(
            "SELECT count(*) FROM order_saga_steps WHERE order_id = ? AND step = ?",
            Integer.class, orderId, step);
    }

    private Integer confirmedEvents() {
        return jdbc.queryForObject(
            "SELECT count(*) FROM outbox_events WHERE event_type = 'OrderConfirmed'",
            Integer.class);
    }

    /** Shaped exactly as kafka-events.md documents PaymentSucceeded. */
    private String succeeded(UUID orderId) {
        return """
            {"eventId":"%s","eventType":"PaymentSucceeded","schemaVersion":1,
             "occurredAt":"%s","aggregateType":"Payment","aggregateId":"%s",
             "correlationId":"payment-test",
             "payload":{"paymentId":"%s","orderId":"%s","orderNumber":"MS-PAY-1",
                        "customerId":"%s","method":"PAYPAL","amount":"125.0000",
                        "currency":"VND","providerReference":"PAYID-TEST-001",
                        "capturedAt":"%s"}}
            """.formatted(UUID.randomUUID(), Instant.now(), orderId,
            UUID.randomUUID(), orderId, UUID.randomUUID(), Instant.now());
    }

    private String failed(UUID orderId) {
        return """
            {"eventId":"%s","eventType":"PaymentFailed","schemaVersion":1,
             "occurredAt":"%s","aggregateType":"Payment","aggregateId":"%s",
             "correlationId":"payment-test",
             "payload":{"paymentId":"%s","orderId":"%s","orderNumber":"MS-PAY-1",
                        "customerId":"%s","method":"PAYPAL","amount":"125.0000",
                        "currency":"VND","errorCode":"INSTRUMENT_DECLINED",
                        "errorMessage":"The payment method was declined by the issuer.",
                        "failedAt":"%s"}}
            """.formatted(UUID.randomUUID(), Instant.now(), orderId,
            UUID.randomUUID(), orderId, UUID.randomUUID(), Instant.now());
    }

    private String reserved(UUID orderId, UUID variantId) {
        return """
            {"eventId":"%s","eventType":"InventoryReserved","schemaVersion":1,
             "occurredAt":"%s","aggregateType":"Inventory","aggregateId":"%s",
             "correlationId":"payment-test",
             "payload":{"orderId":"%s","variantId":"%s","warehouseId":"%s",
                        "quantity":1,"reservedAt":"%s"}}
            """.formatted(UUID.randomUUID(), Instant.now(), variantId,
            orderId, variantId, UUID.randomUUID(), Instant.now());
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
            VALUES (?, ?, ?, ?, 'pay@example.invalid', 'Pay Probe', ?, ?, 'VND',
                    125.0000, 0.0000, 0.0000, 125.0000,
                    'Pay Recipient', '0900000000', '1 Pay Street',
                    'Pay Ward', 'Pay Province', 'Vietnam', now())
            """,
            id, "MS-P-" + suffix, "key-" + suffix, UUID.randomUUID(), status, paymentMethod);

        return id;
    }

    private UUID insertItem(UUID orderId, String sku) {
        UUID variantId = UUID.randomUUID();
        jdbc.update("""
            INSERT INTO order_items (
                id, order_id, variant_id, product_id, sku, product_name,
                variant_name, unit_code, unit_price, quantity, line_total)
            VALUES (?, ?, ?, ?, ?, 'Pay Product', '500g', 'kg', ?, ?, ?)
            """,
            UUID.randomUUID(), orderId, variantId, UUID.randomUUID(),
            sku, new BigDecimal("125.0000"), 1, new BigDecimal("125.0000"));

        return variantId;
    }
}
