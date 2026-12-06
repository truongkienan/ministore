package com.ministore.payment;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * That the payment schema protects the money — TASK-102.
 *
 * The task's expected result is "migrations run; a payment with its attempt
 * history persists correctly", and Flyway succeeding covers the first half. The
 * second half is what these assert, by VIOLATING each constraint rather than by
 * inserting a valid row and trusting the rest.
 *
 * That distinction is the point. A schema whose constraints are never exercised
 * is the "green suite over a non-functioning mechanism" shape this project hit
 * five separate times in one day — and `CHECK (captured_amount <= amount)` is
 * trivial to write the wrong way round, with nothing noticing until a capture
 * exceeds what was owed in production.
 *
 * Arguably TASK-109's scope, since that is the Phase 10 test suite. Written here
 * because a constraint is cheapest to verify in the task that creates it, and
 * because these four are not behaviour — they are the guarantees
 * database-design.md calls "the three things that protect the money".
 */
class PaymentSchemaTest extends AbstractIntegrationTest {

    /**
     * Flyway ran and produced every table this service owns.
     *
     * FIVE since TASK-106, not the four database-design.md lists.
     * `paypal_webhook_events` is new and the assertion is EXACT, so adding it
     * failed this test — correctly. A migration that creates a table nobody
     * listed is exactly what an exact assertion is for, and the alternative
     * (`contains`, so extra tables pass silently) would let a stray CREATE
     * through forever.
     *
     * containsExactlyInAnyOrder, not containsExactly, and the first version got
     * that wrong. `order by table_name` sorts by the DATABASE's collation, and
     * this container put payment_transactions BEFORE payments — underscore
     * (0x5F) precedes 's' in byte order, while a locale that ignores punctuation
     * at the primary level would compare "paymenttransactions" against
     * "payments" and flip them. Asserting an order makes the test depend on the
     * container's locale, which is the same collation sensitivity TASK-096 hit
     * when a default btree index could not serve a prefix LIKE. The set is what
     * matters here; the order is not.
     */
    @Test
    void theMigrationCreatesEveryTableThisServiceOwns() {
        List<String> tables = jdbc.queryForList(
            """
            select table_name from information_schema.tables
            where table_schema = 'public' and table_name <> 'flyway_schema_history'
            """, String.class);

        assertThat(tables).containsExactlyInAnyOrder(
            "outbox_events", "payment_methods", "payments", "payment_transactions",
            // TASK-106. Deduplicates PayPal's at-least-once webhook delivery.
            "paypal_webhook_events");
    }

    /**
     * The two methods the store accepts, seeded by V1 because
     * payments.method_code is a foreign key to them — an empty table would make
     * every payment insert fail.
     */
    @Test
    void theTwoPaymentMethodsAreSeededAndDistinguishedByCapture() {
        List<Map<String, Object>> methods = jdbc.queryForList(
            "select code, requires_online_capture from payment_methods order by display_order");

        assertThat(methods).hasSize(2);
        assertThat(methods.get(0)).containsEntry("code", "PAYPAL")
            .containsEntry("requires_online_capture", true);
        assertThat(methods.get(1)).containsEntry("code", "COD")
            .containsEntry("requires_online_capture", false);
    }

    /** A payment and its attempt history persist together — the task's words. */
    @Test
    void aPaymentPersistsWithItsAttemptHistory() {
        UUID payment = insertPayment("PAYPAL", "125.5000");
        insertTransaction(payment, "AUTHORIZE", "PAYPAL-AUTH-1");
        insertTransaction(payment, "CAPTURE", "PAYPAL-CAP-1");

        assertThat(jdbc.queryForObject(
            "select count(*) from payment_transactions where payment_id = ?",
            Integer.class, payment)).isEqualTo(2);

        assertThat(jdbc.queryForObject(
            "select amount from payments where id = ?", String.class, payment))
            .as("NUMERIC(19,4) keeps the scale rather than rounding it away")
            .isEqualTo("125.5000");
    }

    // --- the four guarantees, each proven by breaking it ---

    /** An order cannot acquire a second payment record. */
    @Test
    void aSecondPaymentForOneOrderIsRejected() {
        UUID first = insertPayment("COD", "10.0000");
        UUID orderId = jdbc.queryForObject(
            "select order_id from payments where id = ?", UUID.class, first);

        assertThatThrownBy(() -> jdbc.update("""
            INSERT INTO payments
                (id, order_id, order_number, customer_id, method_code, status,
                 currency, amount, idempotency_key)
            VALUES (?, ?, 'MS-2026-DUP', ?, 'COD', 'PENDING', 'USD', 10.0000, ?)
            """, UUID.randomUUID(), orderId, UUID.randomUUID(), "key-second"))
            .as("uq_payments_order — one order, one payment record")
            .isInstanceOf(DataIntegrityViolationException.class);
    }

    /**
     * THE ANTI-DOUBLE-CHARGE GUARANTEE. A retried request carries the same key
     * and the duplicate insert fails rather than charging twice.
     */
    @Test
    void aDuplicateIdempotencyKeyIsRejected() {
        UUID first = insertPayment("PAYPAL", "50.0000");
        String key = jdbc.queryForObject(
            "select idempotency_key from payments where id = ?", String.class, first);

        assertThatThrownBy(() -> jdbc.update("""
            INSERT INTO payments
                (id, order_id, order_number, customer_id, method_code, status,
                 currency, amount, idempotency_key)
            VALUES (?, ?, 'MS-2026-RETRY', ?, 'PAYPAL', 'PENDING', 'USD', 50.0000, ?)
            """, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), key))
            .as("uq_payments_idempotency_key — the only reliable defence against "
                + "a double charge on a network timeout")
            .isInstanceOf(DataIntegrityViolationException.class);
    }

    /** You cannot capture more than was owed. */
    @Test
    void capturingMoreThanTheAmountIsRejected() {
        UUID payment = insertPayment("PAYPAL", "100.0000");

        assertThatThrownBy(() -> jdbc.update(
            "update payments set captured_amount = 100.0001 where id = ?", payment))
            .as("ck_payments_captured_within_amount")
            .isInstanceOf(DataIntegrityViolationException.class);
    }

    /** Nor refund more than was captured. */
    @Test
    void refundingMoreThanWasCapturedIsRejected() {
        UUID payment = insertPayment("PAYPAL", "100.0000");
        jdbc.update("update payments set captured_amount = 40.0000 where id = ?", payment);

        assertThatThrownBy(() -> jdbc.update(
            "update payments set refunded_amount = 40.0001 where id = ?", payment))
            .as("ck_payments_refunded_within_captured")
            .isInstanceOf(DataIntegrityViolationException.class);
    }

    /**
     * THE ONE THAT INVERTS THE HOUSE PATTERN. Every other child table in this
     * project cascades from its parent; these do not.
     *
     * "Deleting a payment that has transactions must fail, loudly — a cascade
     * here would erase the evidence of a charge." This test is what stops
     * someone aligning the FK with the other services and silently turning
     * dispute evidence into collateral damage.
     */
    @Test
    void deletingAPaymentThatHasTransactionsIsRefusedRatherThanCascaded() {
        UUID payment = insertPayment("PAYPAL", "75.0000");
        insertTransaction(payment, "CAPTURE", "PAYPAL-CAP-2");

        assertThatThrownBy(() -> jdbc.update("delete from payments where id = ?", payment))
            .as("ON DELETE RESTRICT, never CASCADE — financial records are evidence")
            .isInstanceOf(DataIntegrityViolationException.class);

        assertThat(jdbc.queryForObject(
            "select count(*) from payment_transactions where payment_id = ?",
            Integer.class, payment))
            .as("the ledger row survives the refused delete")
            .isEqualTo(1);
    }

    /**
     * Webhook idempotency: PayPal retries webhooks, and the partial unique index
     * makes a replay a no-op.
     */
    @Test
    void aReplayedProviderReferenceForTheSameTypeIsRejected() {
        UUID payment = insertPayment("PAYPAL", "20.0000");
        insertTransaction(payment, "WEBHOOK", "PAYPAL-EVT-9");

        assertThatThrownBy(() -> insertTransaction(payment, "WEBHOOK", "PAYPAL-EVT-9"))
            .as("uq_payment_transactions_provider_ref — a retried webhook is a no-op")
            .isInstanceOf(DataIntegrityViolationException.class);
    }

    /**
     * But the SAME reference under a DIFFERENT type is fine, because the unique
     * key is the pair — PayPal reuses one order id across authorize and capture.
     */
    @Test
    void theSameProviderReferenceUnderADifferentTypeIsAllowed() {
        UUID payment = insertPayment("PAYPAL", "20.0000");
        insertTransaction(payment, "AUTHORIZE", "PAYPAL-ORDER-7");
        insertTransaction(payment, "CAPTURE", "PAYPAL-ORDER-7");

        assertThat(jdbc.queryForObject(
            "select count(*) from payment_transactions where provider_reference = ?",
            Integer.class, "PAYPAL-ORDER-7")).isEqualTo(2);
    }

    /**
     * THE PARTIAL INDEX'S WHOLE REASON. provider_reference is NULL for a COD
     * transaction, which has no provider, so two of them must coexist.
     *
     * Without `WHERE provider_reference IS NOT NULL` this would fail — and that
     * is the OPPOSITE of TASK-096's choice on order_saga_steps, where
     * NULLS NOT DISTINCT was added so two NULLs WOULD collide and stop a step
     * being recorded twice. Same database feature, opposite requirement, which
     * is exactly why both deserve a test.
     */
    @Test
    void twoTransactionsWithNoProviderReferenceCoexist() {
        UUID payment = insertPayment("COD", "30.0000");
        insertTransaction(payment, "CAPTURE", null);
        insertTransaction(payment, "CAPTURE", null);

        assertThat(jdbc.queryForObject(
            "select count(*) from payment_transactions where payment_id = ?",
            Integer.class, payment))
            .as("COD has no provider, so a NULL reference repeats legitimately")
            .isEqualTo(2);
    }
}
