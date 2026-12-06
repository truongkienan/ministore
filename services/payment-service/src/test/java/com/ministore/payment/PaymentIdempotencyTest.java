package com.ministore.payment;

import com.ministore.payment.client.PayPalOrdersClient;
import com.ministore.payment.config.PayPalProperties;
import com.ministore.payment.service.PayPalPaymentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A repeated capture never charges twice — TASK-108's expected result.
 *
 * ---------------------------------------------------------------------------
 * THREE MECHANISMS, AND ONLY TWO OF THEM CAN BE TESTED HERE.
 * ---------------------------------------------------------------------------
 * 1. `SELECT ... FOR UPDATE` on the payment, so concurrent captures serialise.
 * 2. The already-CAPTURED guard, returning the original result.
 * 3. `PayPal-Request-Id`, so PayPal itself would refuse a second charge.
 *
 * The third is PayPal's behaviour and cannot be asserted without a settled
 * payment and a deliberate double call against the live sandbox. It is the
 * backstop, not the mechanism — and the point of (1) and (2) is that this
 * service must be correct at its OWN boundary rather than delegating that to
 * the provider. Those two are what is asserted.
 *
 * `PayPalOrdersClient` is mocked so "did it charge twice?" becomes a question
 * about calls rather than about money. Counting calls is the only way to answer
 * it: a test that checked the payment ended CAPTURED would pass whether PayPal
 * was called once or five times.
 */
@DisplayName("a repeated capture never charges twice")
class PaymentIdempotencyTest extends AbstractIntegrationTest {

    @Autowired private PayPalPaymentService paypal;
    @Autowired private PayPalProperties properties;
    @MockitoBean private PayPalOrdersClient client;

    private final AtomicInteger captures = new AtomicInteger();

    /** A capture response PayPal would consider settled. */
    private PayPalOrdersClient.PayPalOrder settledCapture(String captureId) {
        return new PayPalOrdersClient.PayPalOrder(
            "PPORDER-1", "COMPLETED", Optional.empty(),
            Optional.of(new PayPalOrdersClient.Capture(captureId, "COMPLETED", Optional.empty())),
            "{\"id\":\"PPORDER-1\"}");
    }

    @BeforeEach
    void payPalAlwaysSettles() {
        captures.set(0);
        when(client.captureOrder(anyString())).thenAnswer(invocation -> {
            captures.incrementAndGet();
            return settledCapture("CAP-" + UUID.randomUUID());
        });
    }

    /** An AUTHORIZED PayPal payment with a provider reference to capture against. */
    private UUID orderAwaitingCapture() {
        UUID payment = insertPayment("PAYPAL", "125.50");
        jdbc.update("UPDATE payments SET status = 'AUTHORIZED', provider_reference = ? "
            + "WHERE id = ?", "PPORDER-1", payment);
        return jdbc.queryForObject(
            "SELECT order_id FROM payments WHERE id = ?", UUID.class, payment);
    }

    /**
     * THE SECOND CAPTURE RETURNS THE ORIGINAL RESULT AND DOES NOT CALL PAYPAL.
     *
     * Both halves matter. Returning `false` or throwing would tell a client
     * whose first request actually succeeded that the payment failed — and the
     * natural response to that is to try again, or to tell the shopper their
     * money did not go through when it did.
     */
    @Test
    void aRepeatedCaptureReturnsTheOriginalResultWithoutCallingPayPalAgain() {
        UUID order = orderAwaitingCapture();

        assertThat(paypal.capture(order)).isTrue();
        assertThat(paypal.capture(order))
            .as("a retry must return the ORIGINAL result, not an error")
            .isTrue();

        verify(client, times(1)).captureOrder(anyString());
    }

    /** And it writes no second transaction row, so the ledger stays honest. */
    @Test
    void aRepeatedCaptureWritesNoSecondTransaction() {
        UUID order = orderAwaitingCapture();

        paypal.capture(order);
        paypal.capture(order);

        Integer rows = jdbc.queryForObject(
            "SELECT count(*) FROM payment_transactions WHERE type = 'CAPTURE'", Integer.class);
        assertThat(rows).isEqualTo(1);
    }

    /** Nor a second PaymentSucceeded, which order-service would act on twice. */
    @Test
    void aRepeatedCaptureQueuesOnlyOneEvent() {
        UUID order = orderAwaitingCapture();

        paypal.capture(order);
        paypal.capture(order);

        Integer rows = jdbc.queryForObject(
            "SELECT count(*) FROM outbox_events WHERE event_type = 'PaymentSucceeded'",
            Integer.class);
        assertThat(rows).isEqualTo(1);
    }

    /**
     * CONCURRENT CAPTURES CALL PAYPAL ONCE BETWEEN THEM.
     *
     * **This is the test the status guard alone cannot pass.** Sequentially the
     * guard is enough; concurrently two requests — an impatient shopper
     * double-clicking, or a client retrying something that had in fact
     * succeeded — both read AUTHORIZED, both pass it, and both charge. The
     * `SELECT ... FOR UPDATE` is what serialises them, and nothing but a
     * concurrent test can show it is there.
     */
    @Test
    void concurrentCapturesChargeOnlyOnce() throws Exception {
        UUID order = orderAwaitingCapture();

        int callers = 4;
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(callers);
        AtomicInteger succeeded = new AtomicInteger();

        var pool = Executors.newFixedThreadPool(callers);
        try {
            for (int i = 0; i < callers; i++) {
                pool.submit(() -> {
                    try {
                        start.await();
                        if (paypal.capture(order)) {
                            succeeded.incrementAndGet();
                        }
                    } catch (Exception e) {
                        // Counted by absence: a thrown capture is not a success.
                    } finally {
                        done.countDown();
                    }
                });
            }

            start.countDown();
            assertThat(done.await(30, TimeUnit.SECONDS)).as("every caller finished").isTrue();
        } finally {
            pool.shutdownNow();
        }

        assertThat(captures)
            .as("%d concurrent captures must reach PayPal ONCE", callers)
            .hasValue(1);

        Integer transactions = jdbc.queryForObject(
            "SELECT count(*) FROM payment_transactions WHERE type = 'CAPTURE'", Integer.class);
        assertThat(transactions).as("and leave one ledger row").isEqualTo(1);
    }

    /**
     * THE TIMEOUT IS CONFIGURED, because the default is to wait forever.
     *
     * Asserted on the bound value rather than on the yml text: what matters is
     * that `PayPalConfig` has something finite to hand the request factory. A
     * `RestClient` built with no factory has NO read timeout, so a PayPal
     * connection that accepts and then says nothing holds a request thread
     * until the container gives up — and enough of those exhaust the pool and
     * take down every endpoint in the service, not just payments.
     */
    @Test
    void aFiniteTimeoutIsConfiguredForPayPalCalls() {
        assertThat(properties.effectiveTimeout())
            .as("without this, a hung PayPal connection holds a thread forever")
            .isPositive()
            .isLessThanOrEqualTo(Duration.ofSeconds(30));
    }

    /**
     * AND AN ABSENT TIMEOUT FALLS BACK RATHER THAN DISABLING THE PROTECTION.
     *
     * Zero means "wait forever" to `JdkClientHttpRequestFactory`, so treating
     * an unset value as zero would quietly reinstate the defect the property
     * exists to prevent.
     */
    @Test
    void anAbsentOrZeroTimeoutFallsBackToTheDefault() {
        PayPalProperties none = new PayPalProperties(
            "id", "secret", "https://x", "", java.util.Set.of("USD"), null);
        PayPalProperties zero = new PayPalProperties(
            "id", "secret", "https://x", "", java.util.Set.of("USD"), Duration.ZERO);

        assertThat(none.effectiveTimeout()).isPositive();
        assertThat(zero.effectiveTimeout())
            .as("zero means WAIT FOREVER to the request factory")
            .isPositive();
    }
}
