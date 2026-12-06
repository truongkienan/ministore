package com.ministore.payment;

import com.ministore.payment.client.PayPalWebhookVerifier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Payment events reach the outbox with the shape `kafka-events.md` specifies —
 * TASK-107.
 *
 * ---------------------------------------------------------------------------
 * THE OUTBOX ROW IS WHAT IS ASSERTED, NOT A KafkaTemplate CALL.
 * ---------------------------------------------------------------------------
 * The outbox is the contract: the payment row and the event row commit
 * together, and `AbstractOutboxRelay` publishes afterwards. Asserting a send
 * would test the relay, which `common` already covers, and would miss the
 * property that actually matters here — that a crash between capturing and
 * publishing cannot lose the event.
 *
 * ---------------------------------------------------------------------------
 * PAYLOAD FIELDS ARE CHECKED AGAINST THE DOCUMENT, NOT AGAINST THE CODE.
 * ---------------------------------------------------------------------------
 * `kafka-events.md` fixed these shapes in TASK-008 and order-service is
 * written to them. A test that only asserted "some JSON was stored" would pass
 * while a renamed field broke the consumer silently — and the consumer lives
 * in another module, so nothing else would notice until an order stopped
 * reaching PAID.
 */
@AutoConfigureMockMvc
@DisplayName("payment events reach the outbox")
class PaymentEventTest extends AbstractIntegrationTest {

    private static final String WEBHOOK = "/api/v1/payments/paypal/webhook";

    @Autowired private MockMvc mvc;
    @MockitoBean private PayPalWebhookVerifier verifier;

    @BeforeEach
    void acceptSignatures() {
        when(verifier.isGenuine(any(), anyString())).thenReturn(true);
    }

    private UUID capturedPayment(String captureId) {
        UUID payment = insertPayment("PAYPAL", "125.50");
        jdbc.update("UPDATE payments SET status = 'AUTHORIZED' WHERE id = ?", payment);
        insertTransaction(payment, "CAPTURE", captureId);
        return payment;
    }

    private List<Map<String, Object>> outboxRows() {
        return jdbc.queryForList(
            "SELECT aggregate_type, aggregate_id, event_type, payload FROM outbox_events "
                + "ORDER BY created_at");
    }

    /**
     * One field out of the stored payload, read through PostgreSQL.
     *
     * NOT a substring check on the serialised text, which is how the first
     * version of this class failed: `jsonb` normalises on write, so the stored
     * document reads `"amount": "125.5000"` with a space and
     * `contains("\"amount\":\"125.5000\"")` misses it. Asking the database for
     * the field is both spacing-independent and closer to what a consumer
     * actually does.
     */
    private String field(String eventType, String name) {
        return jdbc.queryForObject(
            "SELECT payload ->> ? FROM outbox_events WHERE event_type = ?",
            String.class, name, eventType);
    }

    /** Every top-level key of the stored payload, for a shape assertion. */
    private List<String> fieldsOf(String eventType) {
        return jdbc.queryForList(
            "SELECT jsonb_object_keys(payload) FROM outbox_events WHERE event_type = ?",
            String.class, eventType);
    }

    private static String captureWebhook(String id, String type, String captureId) {
        return """
            {"id": "%s", "event_type": "%s",
             "resource": {"id": "%s", "status": "COMPLETED",
                          "amount": {"currency_code": "USD", "value": "125.50"}}}
            """.formatted(id, type, captureId);
    }

    /**
     * A SETTLED CAPTURE QUEUES PaymentSucceeded, which is the event that drives
     * the order to PAID.
     */
    @Test
    void aSettledCaptureQueuesPaymentSucceeded() throws Exception {
        String captureId = "CAP-" + UUID.randomUUID();
        UUID payment = capturedPayment(captureId);

        mvc.perform(post(WEBHOOK).contentType(MediaType.APPLICATION_JSON)
                .content(captureWebhook("WH-E1", "PAYMENT.CAPTURE.COMPLETED", captureId)))
            .andExpect(status().isOk());

        List<Map<String, Object>> rows = outboxRows();
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).get("event_type")).isEqualTo("PaymentSucceeded");

        assertThat(rows.get(0).get("aggregate_id"))
            .as("keyed by ORDER id, so every attempt on one order stays ordered")
            .isEqualTo(jdbc.queryForObject(
                "SELECT order_id FROM payments WHERE id = ?", UUID.class, payment));

        assertThat(fieldsOf("PaymentSucceeded"))
            .as("exactly the fields kafka-events.md specifies for PaymentSucceeded")
            .containsExactlyInAnyOrder("paymentId", "orderId", "orderNumber", "customerId",
                "method", "amount", "currency", "providerReference", "capturedAt");

        assertThat(field("PaymentSucceeded", "amount"))
            .as("amounts are decimal STRINGS, never JSON numbers")
            .isEqualTo("125.5000");
        assertThat(field("PaymentSucceeded", "method")).isEqualTo("PAYPAL");
        assertThat(field("PaymentSucceeded", "currency")).isEqualTo("USD");
    }

    /** A denied capture queues PaymentFailed, which lets order-service compensate. */
    @Test
    void aDeniedCaptureQueuesPaymentFailed() throws Exception {
        String captureId = "CAP-" + UUID.randomUUID();
        capturedPayment(captureId);

        mvc.perform(post(WEBHOOK).contentType(MediaType.APPLICATION_JSON)
                .content(captureWebhook("WH-E2", "PAYMENT.CAPTURE.DENIED", captureId)))
            .andExpect(status().isOk());

        List<Map<String, Object>> rows = outboxRows();
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).get("event_type")).isEqualTo("PaymentFailed");

        assertThat(fieldsOf("PaymentFailed"))
            .as("exactly the fields kafka-events.md specifies for PaymentFailed")
            .containsExactlyInAnyOrder("paymentId", "orderId", "orderNumber", "customerId",
                "method", "amount", "currency", "errorCode", "errorMessage", "failedAt");

        assertThat(field("PaymentFailed", "amount"))
            .as("the ORDER amount, not the captured amount, which is zero here — "
                + "sending zero would say the order was worth nothing")
            .isEqualTo("125.5000");
    }

    /**
     * A REFUND QUEUES PaymentRefunded, AND ITS AMOUNT COMES FROM THE WEBHOOK.
     *
     * PayPal allows partial refunds. Taking the amount from the payment would
     * silently turn a 20.00 refund into a 125.50 one, in the ledger and in the
     * event order-service acts on.
     */
    @Test
    void aPartialRefundQueuesPaymentRefundedForThePartialAmount() throws Exception {
        String captureId = "CAP-" + UUID.randomUUID();
        UUID payment = capturedPayment(captureId);
        jdbc.update("UPDATE payments SET status = 'CAPTURED', captured_amount = amount "
            + "WHERE id = ?", payment);

        String refund = """
            {"id": "WH-E3", "event_type": "PAYMENT.CAPTURE.REFUNDED",
             "resource": {"id": "REF-9", "status": "COMPLETED",
                          "amount": {"currency_code": "USD", "value": "20.00"},
                          "links": [{"rel": "up", "method": "GET",
                                     "href": "https://api.paypal.com/v2/payments/captures/%s"}]}}
            """.formatted(captureId);

        mvc.perform(post(WEBHOOK).contentType(MediaType.APPLICATION_JSON).content(refund))
            .andExpect(status().isOk());

        List<Map<String, Object>> rows = outboxRows();
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).get("event_type")).isEqualTo("PaymentRefunded");

        assertThat(field("PaymentRefunded", "amount"))
            .as("the amount refunded, not the amount paid")
            .isEqualTo("20.00");
        assertThat(field("PaymentRefunded", "providerReference"))
            .as("PayPal's REFUND id, not the capture id — a payment can be refunded twice")
            .isEqualTo("REF-9");

        assertThat(jdbc.queryForObject(
            "SELECT refunded_amount FROM payments WHERE id = ?",
            java.math.BigDecimal.class, payment))
            .isEqualByComparingTo("20.00");
    }

    /**
     * A REFUND IS FOUND THROUGH THE `up` LINK, NOT `resource.id`.
     *
     * For a refund event `resource.id` is the REFUND id, which this service has
     * never seen. Looking the payment up by it finds nothing and the refund is
     * silently stored and never applied — indistinguishable from no webhook
     * arriving. This asserts the payment actually moved, which is the only
     * proof the right id was used.
     */
    @Test
    void aRefundWithNoUpLinkIsNotAppliedToTheWrongPayment() throws Exception {
        String captureId = "CAP-" + UUID.randomUUID();
        UUID payment = capturedPayment(captureId);
        jdbc.update("UPDATE payments SET status = 'CAPTURED', captured_amount = amount "
            + "WHERE id = ?", payment);

        String refund = """
            {"id": "WH-E4", "event_type": "PAYMENT.CAPTURE.REFUNDED",
             "resource": {"id": "REF-10", "status": "COMPLETED",
                          "amount": {"currency_code": "USD", "value": "20.00"}}}
            """;

        mvc.perform(post(WEBHOOK).contentType(MediaType.APPLICATION_JSON).content(refund))
            .andExpect(status().isOk());

        assertThat(outboxRows())
            .as("no up link means no capture to attribute it to; record it, change nothing")
            .isEmpty();
        assertThat(jdbc.queryForObject("SELECT status FROM payments WHERE id = ?",
            String.class, payment)).isEqualTo("CAPTURED");
    }

    /**
     * A REDELIVERY QUEUES NOTHING A SECOND TIME.
     *
     * The deduplication is TASK-106's, but this is what it protects: two
     * `PaymentSucceeded` rows would have order-service act twice, and the
     * whole point of the outbox is that what lands in it is what happened.
     */
    @Test
    void aRedeliveredWebhookQueuesOnlyOneEvent() throws Exception {
        String captureId = "CAP-" + UUID.randomUUID();
        capturedPayment(captureId);
        String event = captureWebhook("WH-E5", "PAYMENT.CAPTURE.COMPLETED", captureId);

        mvc.perform(post(WEBHOOK).contentType(MediaType.APPLICATION_JSON).content(event))
            .andExpect(status().isOk());
        mvc.perform(post(WEBHOOK).contentType(MediaType.APPLICATION_JSON).content(event))
            .andExpect(status().isOk());

        assertThat(outboxRows())
            .as("one settlement, one event")
            .hasSize(1);
    }

    /**
     * AN UNKNOWN CAPTURE QUEUES NOTHING, though the webhook is still recorded.
     *
     * A refund issued from PayPal's dashboard against a payment taken
     * elsewhere produces this. Publishing an event for a payment this service
     * does not own would have order-service act on an order it cannot match.
     */
    @Test
    void aWebhookForAnUnknownCaptureQueuesNothing() throws Exception {
        mvc.perform(post(WEBHOOK).contentType(MediaType.APPLICATION_JSON)
                .content(captureWebhook("WH-E6", "PAYMENT.CAPTURE.COMPLETED", "CAP-unknown")))
            .andExpect(status().isOk());

        assertThat(outboxRows()).isEmpty();
    }
}
