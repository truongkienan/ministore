package com.ministore.payment;

import com.ministore.payment.client.PayPalWebhookVerifier;
import com.ministore.payment.domain.PaymentStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The PayPal webhook endpoint — TASK-106's expected result, both halves: "an
 * unsigned or tampered webhook is rejected; a valid one updates payment status
 * exactly once."
 *
 * ---------------------------------------------------------------------------
 * THE VERIFIER IS MOCKED, AND THAT IS THE ONLY HONEST WAY TO TEST THIS HALF.
 * ---------------------------------------------------------------------------
 * A genuine signature can only be produced by PayPal, signing a payload with a
 * private key nobody here holds — so "a valid one" cannot be constructed
 * locally at all. Mocking `PayPalWebhookVerifier` is what lets the second half
 * of the expected result be tested; the verifier's OWN behaviour is tested
 * separately in `PayPalWebhookVerifierTest`, which never mocks it.
 *
 * The split matters: mocking the verifier here and nowhere else means a
 * verifier that started returning true unconditionally would still be caught.
 *
 * ---------------------------------------------------------------------------
 * THE DEFAULT IS REFUSAL, SET IN @BeforeEach.
 * ---------------------------------------------------------------------------
 * `isGenuine` is stubbed false for every test and opened only where a test
 * needs it. A mock defaulting to false mirrors the real class, which fails
 * closed — and means a test that forgets to stub it gets a rejection rather
 * than an accidental success.
 */
@AutoConfigureMockMvc
@DisplayName("the PayPal webhook endpoint")
class PayPalWebhookApiTest extends AbstractIntegrationTest {

    private static final String WEBHOOK = "/api/v1/payments/paypal/webhook";

    @Autowired private MockMvc mvc;
    @MockitoBean private PayPalWebhookVerifier verifier;

    @BeforeEach
    void refuseByDefault() {
        when(verifier.isGenuine(any(), anyString())).thenReturn(false);
    }

    private void acceptSignatures() {
        when(verifier.isGenuine(any(), anyString())).thenReturn(true);
    }

    private static String captureEvent(String eventId, String type, String captureId) {
        return """
            {"id": "%s",
             "event_type": "%s",
             "resource_type": "capture",
             "resource": {"id": "%s", "status": "COMPLETED",
                          "amount": {"currency_code": "USD", "value": "125.50"}}}
            """.formatted(eventId, type, captureId);
    }

    /** A PAYPAL capture transaction pointing at a fresh payment. */
    private UUID paymentAwaitingSettlement(String captureId) {
        UUID payment = insertPayment("PAYPAL", "125.50");
        jdbc.update("UPDATE payments SET status = 'AUTHORIZED' WHERE id = ?", payment);
        insertTransaction(payment, "CAPTURE", captureId);
        return payment;
    }

    private PaymentStatus statusOf(UUID payment) {
        return PaymentStatus.valueOf(jdbc.queryForObject(
            "SELECT status FROM payments WHERE id = ?", String.class, payment));
    }

    // =====================================================================
    //  Half one: an unsigned or tampered webhook is rejected
    // =====================================================================

    /**
     * AN UNVERIFIABLE WEBHOOK IS REFUSED AND CHANGES NOTHING.
     *
     * The payment assertion is the one that matters. A 400 with the payment
     * already moved would satisfy the status code and miss the point entirely.
     */
    @Test
    void anUnverifiedWebhookIsRejectedAndMovesNothing() throws Exception {
        String captureId = "CAP-" + UUID.randomUUID();
        UUID payment = paymentAwaitingSettlement(captureId);

        mvc.perform(post(WEBHOOK)
                .contentType(MediaType.APPLICATION_JSON)
                .content(captureEvent("WH-1", "PAYMENT.CAPTURE.COMPLETED", captureId)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("WEBHOOK_NOT_VERIFIED"));

        assertThat(statusOf(payment))
            .as("a webhook nobody could verify must not move money")
            .isEqualTo(PaymentStatus.AUTHORIZED);
    }

    /** And it leaves no event row, so a later genuine delivery is not swallowed. */
    @Test
    void anUnverifiedWebhookIsNotRecordedAsSeen() throws Exception {
        mvc.perform(post(WEBHOOK)
                .contentType(MediaType.APPLICATION_JSON)
                .content(captureEvent("WH-2", "PAYMENT.CAPTURE.COMPLETED", "CAP-x")))
            .andExpect(status().isBadRequest());

        Integer rows = jdbc.queryForObject(
            "SELECT count(*) FROM paypal_webhook_events WHERE event_id = 'WH-2'",
            Integer.class);

        assertThat(rows)
            .as("recording a rejected webhook would make the real one a DUPLICATE "
                + "and silently discard it")
            .isZero();
    }

    /**
     * A VERIFIED BUT MALFORMED BODY IS THE SAME REFUSAL, deliberately.
     *
     * An attacker probing this endpoint should not be able to tell which part
     * of their forgery was wrong, so "bad signature" and "nonsense body" are
     * one answer.
     */
    @Test
    void aVerifiedButUnparseableBodyIsTheSameRefusal() throws Exception {
        acceptSignatures();

        mvc.perform(post(WEBHOOK)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{not json at all"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("WEBHOOK_NOT_VERIFIED"));
    }

    /** A verified event with no id cannot be deduplicated, so it is refused. */
    @Test
    void aVerifiedEventWithNoIdIsRefused() throws Exception {
        acceptSignatures();

        mvc.perform(post(WEBHOOK)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"event_type": "PAYMENT.CAPTURE.COMPLETED", "resource": {"id": "CAP-y"}}
                    """))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("WEBHOOK_NOT_VERIFIED"));
    }

    // =====================================================================
    //  Half two: a valid one updates payment status exactly once
    // =====================================================================

    /** COMPLETED settles the payment that TASK-105 left AUTHORIZED. */
    @Test
    void aCompletedCaptureSettlesThePayment() throws Exception {
        acceptSignatures();
        String captureId = "CAP-" + UUID.randomUUID();
        UUID payment = paymentAwaitingSettlement(captureId);

        mvc.perform(post(WEBHOOK)
                .contentType(MediaType.APPLICATION_JSON)
                .content(captureEvent("WH-3", "PAYMENT.CAPTURE.COMPLETED", captureId)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.outcome").value("APPLIED"));

        assertThat(statusOf(payment)).isEqualTo(PaymentStatus.CAPTURED);
    }

    /**
     * EXACTLY ONCE: A REDELIVERY IS A 200 THAT CHANGES NOTHING.
     *
     * **This is the assertion TASK-106's expected result turns on.** PayPal
     * retries until it gets a 2xx, so every handler sees the same event again;
     * the second call must be a no-op AND must still answer 200, or PayPal
     * retries it forever.
     */
    @Test
    void aRedeliveredWebhookIsAcknowledgedWithoutActingTwice() throws Exception {
        acceptSignatures();
        String captureId = "CAP-" + UUID.randomUUID();
        UUID payment = paymentAwaitingSettlement(captureId);
        String event = captureEvent("WH-4", "PAYMENT.CAPTURE.COMPLETED", captureId);

        mvc.perform(post(WEBHOOK).contentType(MediaType.APPLICATION_JSON).content(event))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.outcome").value("APPLIED"));

        mvc.perform(post(WEBHOOK).contentType(MediaType.APPLICATION_JSON).content(event))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.outcome").value("DUPLICATE"));

        assertThat(statusOf(payment)).isEqualTo(PaymentStatus.CAPTURED);

        Integer rows = jdbc.queryForObject(
            "SELECT count(*) FROM paypal_webhook_events WHERE event_id = 'WH-4'",
            Integer.class);
        assertThat(rows).as("one delivery, one row").isEqualTo(1);
    }

    /** DENIED fails the payment, which is the eCheck that never cleared. */
    @Test
    void aDeniedCaptureFailsThePayment() throws Exception {
        acceptSignatures();
        String captureId = "CAP-" + UUID.randomUUID();
        UUID payment = paymentAwaitingSettlement(captureId);

        mvc.perform(post(WEBHOOK)
                .contentType(MediaType.APPLICATION_JSON)
                .content(captureEvent("WH-5", "PAYMENT.CAPTURE.DENIED", captureId)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.outcome").value("APPLIED"));

        assertThat(statusOf(payment)).isEqualTo(PaymentStatus.FAILED);
    }

    /**
     * A REVERSAL AFTER SETTLEMENT DOES NOT UNDO IT.
     *
     * `Payment.fail` refuses to overwrite CAPTURED, because money that moved
     * does not un-move: that case is a refund, which TASK-107 owns. Without
     * this the ledger would say FAILED for a payment that was collected.
     */
    @Test
    void aReversalDoesNotRewriteAnAlreadyCapturedPayment() throws Exception {
        acceptSignatures();
        String captureId = "CAP-" + UUID.randomUUID();
        UUID payment = paymentAwaitingSettlement(captureId);
        jdbc.update("UPDATE payments SET status = 'CAPTURED', captured_amount = amount "
            + "WHERE id = ?", payment);

        mvc.perform(post(WEBHOOK)
                .contentType(MediaType.APPLICATION_JSON)
                .content(captureEvent("WH-6", "PAYMENT.CAPTURE.REVERSED", captureId)))
            .andExpect(status().isOk());

        assertThat(statusOf(payment))
            .as("a reversal after settlement is a refund, not a retroactive failure")
            .isEqualTo(PaymentStatus.CAPTURED);
    }

    // =====================================================================
    //  Events this service does not act on
    // =====================================================================

    /**
     * AN UNHANDLED TYPE IS RECORDED AND ACKNOWLEDGED.
     *
     * 200 so PayPal stops retrying, `handled = false` so "we ignore that" and
     * "that never arrived" stay distinguishable — without the row they look
     * identical and only one is a bug.
     */
    @Test
    void anUnhandledTypeIsStoredAndAcknowledged() throws Exception {
        acceptSignatures();

        mvc.perform(post(WEBHOOK)
                .contentType(MediaType.APPLICATION_JSON)
                .content(captureEvent("WH-7", "CHECKOUT.ORDER.APPROVED", "CAP-z")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.outcome").value("IGNORED"));

        Boolean handled = jdbc.queryForObject(
            "SELECT handled FROM paypal_webhook_events WHERE event_id = 'WH-7'",
            Boolean.class);
        assertThat(handled).isFalse();
    }

    /**
     * A WEBHOOK FOR A CAPTURE THIS SERVICE NEVER RECORDED IS KEPT, NOT AN ERROR.
     *
     * A refund issued from PayPal's own dashboard produces exactly this. The
     * event row is the evidence that it happened, and answering anything but
     * 200 would have PayPal redeliver it indefinitely.
     */
    @Test
    void aWebhookForAnUnknownCaptureIsStoredWithoutFailing() throws Exception {
        acceptSignatures();

        mvc.perform(post(WEBHOOK)
                .contentType(MediaType.APPLICATION_JSON)
                .content(captureEvent("WH-8", "PAYMENT.CAPTURE.COMPLETED", "CAP-never-seen")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.outcome").value("APPLIED"));

        Integer rows = jdbc.queryForObject(
            "SELECT count(*) FROM paypal_webhook_events WHERE event_id = 'WH-8'",
            Integer.class);
        assertThat(rows).isEqualTo(1);
    }

    /** The endpoint takes no token, which is the one security exception here. */
    @Test
    void theWebhookNeedsNoCustomerToken() throws Exception {
        acceptSignatures();

        mvc.perform(post(WEBHOOK)
                .contentType(MediaType.APPLICATION_JSON)
                .content(captureEvent("WH-9", "PAYMENT.CAPTURE.COMPLETED", "CAP-q")))
            .andExpect(status().isOk());
    }

    /** The raw body reaches the verifier unparsed — see the verifier's comment. */
    @Test
    void theVerifierSeesTheBodyExactlyAsSent() throws Exception {
        acceptSignatures();
        String event = captureEvent("WH-10", "PAYMENT.CAPTURE.COMPLETED", "CAP-r");

        mvc.perform(post(WEBHOOK)
                .contentType(MediaType.APPLICATION_JSON)
                .content(event))
            .andExpect(status().isOk());

        org.mockito.Mockito.verify(verifier)
            .isGenuine(org.mockito.ArgumentMatchers.<Map<String, String>>any(),
                org.mockito.ArgumentMatchers.eq(event));
    }
}
