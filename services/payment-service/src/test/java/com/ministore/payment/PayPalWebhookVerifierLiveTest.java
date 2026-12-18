package com.ministore.payment;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.ministore.payment.client.PayPalTokenClient;
import com.ministore.payment.client.PayPalWebhookVerifier;
import com.ministore.payment.config.PayPalProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * The verification request reaches PayPal and PayPal refuses a forged
 * signature — TASK-184's webhook half, as far as it can be taken without a
 * publicly reachable URL.
 *
 * ---------------------------------------------------------------------------
 * THIS PATH HAD NEVER EXECUTED AGAINST PAYPAL, AND THE REASON IS INSTRUCTIVE.
 * ---------------------------------------------------------------------------
 * `PAYPAL_WEBHOOK_ID` was blank for the life of the project, so
 * `isWebhookConfigured` short-circuited **every** call: `PayPalWebhookVerifier`
 * refused correctly and `/v1/notifications/verify-webhook-signature` was never
 * asked anything. `PayPalWebhookVerifierTest` covers the logic against a stub,
 * which is the right instrument for the guards — but a stub cannot show that
 * `envelope()` builds a document PayPal accepts, that `fieldFor()` produces the
 * field names the API expects, or that the Authorization header is the one it
 * wants. **Each of those is a one-character mistake away from a verifier that
 * refuses everything for the wrong reason**, which is indistinguishable from
 * working correctly for as long as nothing genuine ever arrives.
 *
 * A listener is registered now, so the call happens.
 *
 * ---------------------------------------------------------------------------
 * PAYPAL ANSWERS **200** FOR A FORGED SIGNATURE, WHICH IS THE WHOLE POINT.
 * ---------------------------------------------------------------------------
 * Measured, not assumed: `{"verification_status":"FAILURE"}` arrives with HTTP
 * **200 OK**, not a 4xx. So a verifier that trusted the HTTP status — the
 * obvious way to write this, and what `.retrieve()` encourages by throwing on
 * an error status — would treat **every forged webhook as genuine**. The
 * production class reads the `verification_status` field instead, and
 * `theRefusalComesFromTheFieldRatherThanTheStatus` pins that premise beside the
 * behaviour, in the manner of v12.6's `noAnnotationRenamesAJsonKey`: if PayPal
 * ever starts answering 4xx the premise test fails and says so, rather than
 * leaving the fail-closed property resting on a fact nobody rechecked.
 *
 * ---------------------------------------------------------------------------
 * WHAT THIS CLASS STILL CANNOT ASSERT, STATED PLAINLY.
 * ---------------------------------------------------------------------------
 * A **genuine** webhook verifying as SUCCESS. That needs PayPal to sign a real
 * transmission, and PayPal signs only what it actually delivers — probed, and
 * the event resource exposes `self` and `resend` and **no transmission
 * sub-resource**, so the five signed headers cannot be fetched from the API at
 * any price. A local stack has no publicly reachable URL, so the delivery
 * cannot land. That half of TASK-184 is recorded as open rather than implied
 * here; the success path is covered against the stub, which says SUCCESS for
 * exactly this reason.
 *
 * It skips without credentials, the convention `PayPalTokenClientTest`
 * established: `infra/.env` is git-ignored, so CI has none and never will.
 * Run it with `set -a && source infra/.env && set +a` first.
 */
@DisplayName("PayPal itself refuses a forged webhook signature")
class PayPalWebhookVerifierLiveTest {

    private static final String SANDBOX = "https://api-m.sandbox.paypal.com";

    /**
     * A realistic event body. Its CONTENT is irrelevant — the signature is
     * forged either way — but it is shaped like a real event so the envelope
     * being built is the one production builds.
     */
    private static final String EVENT_BODY = """
        {"id":"WH-0000000000000000-0000000000000000",\
        "event_type":"PAYMENT.CAPTURE.COMPLETED",\
        "resource_type":"capture",\
        "summary":"Payment completed for $ 25.0 USD",\
        "resource":{"id":"0000000000000000","status":"COMPLETED",\
        "amount":{"currency_code":"USD","value":"25.00"}}}""";

    private static String env(String name) {
        return System.getenv(name);
    }

    private static boolean configured() {
        return env("PAYPAL_CLIENT_ID") != null && !env("PAYPAL_CLIENT_ID").isBlank()
            && env("PAYPAL_CLIENT_SECRET") != null && !env("PAYPAL_CLIENT_SECRET").isBlank()
            && env("PAYPAL_WEBHOOK_ID") != null && !env("PAYPAL_WEBHOOK_ID").isBlank();
    }

    private static PayPalProperties properties() {
        return new PayPalProperties(env("PAYPAL_CLIENT_ID"), env("PAYPAL_CLIENT_SECRET"),
            SANDBOX, env("PAYPAL_WEBHOOK_ID"), Set.of("USD"), Duration.ofSeconds(20));
    }

    /** The five headers, well-formed in shape and signed by nobody. */
    private static Map<String, String> forgedHeaders() {
        Map<String, String> headers = new HashMap<>();
        headers.put("paypal-auth-algo", "SHA256withRSA");
        headers.put("paypal-cert-url",
            SANDBOX + "/v1/notifications/certs/CERT-000000-00000000-00000000");
        headers.put("paypal-transmission-id", "00000000-0000-0000-0000-000000000000");
        headers.put("paypal-transmission-sig", "bm90LWEtcmVhbC1zaWduYXR1cmU=");
        headers.put("paypal-transmission-time", "2026-12-18T00:00:00Z");
        return headers;
    }

    // ===================================================================
    //  The behaviour.
    // ===================================================================

    /**
     * A configured verifier asks PayPal, and PayPal says no.
     *
     * The distinction from `PayPalWebhookVerifierTest` is that **nothing here
     * is stubbed**: a real token is minted, a real envelope is posted, and a
     * real answer is read. A refusal that came from a malformed request would
     * look identical from the outside, which is what the next test exists to
     * rule out.
     */
    @Test
    void aForgedSignatureIsRefusedByPayPalItself() {
        assumeTrue(configured(), "needs PAYPAL_CLIENT_ID/SECRET and a registered PAYPAL_WEBHOOK_ID");

        PayPalProperties paypal = properties();
        PayPalWebhookVerifier verifier = new PayPalWebhookVerifier(
            RestClient.builder(), new PayPalTokenClient(RestClient.builder(), paypal), paypal);

        assertThat(verifier.isGenuine(forgedHeaders(), EVENT_BODY))
            .as("a signature signed by nobody must not verify")
            .isFalse();
    }

    /**
     * THE PREMISE: the refusal is a 200 carrying FAILURE, not an error status.
     *
     * If this ever fails, `PayPalWebhookVerifier` is still correct — it reads
     * the field — but the comment explaining WHY it must read the field has
     * stopped being true, and the next person to simplify it would be right to
     * think the HTTP status would do.
     */
    @Test
    void theRefusalComesFromTheFieldRatherThanTheStatus() {
        assumeTrue(configured(), "needs PAYPAL_CLIENT_ID/SECRET and a registered PAYPAL_WEBHOOK_ID");

        PayPalProperties paypal = properties();
        String token = new PayPalTokenClient(RestClient.builder(), paypal).accessToken();

        String envelope = "{"
            + "\"webhook_id\":\"" + paypal.webhookId() + "\","
            + "\"auth_algo\":\"SHA256withRSA\","
            + "\"cert_url\":\"" + forgedHeaders().get("paypal-cert-url") + "\","
            + "\"transmission_id\":\"00000000-0000-0000-0000-000000000000\","
            + "\"transmission_sig\":\"bm90LWEtcmVhbC1zaWduYXR1cmU=\","
            + "\"transmission_time\":\"2026-12-18T00:00:00Z\","
            + "\"webhook_event\":" + EVENT_BODY + "}";

        ResponseEntity<Map> answer = RestClient.builder().baseUrl(SANDBOX).build()
            .post()
            .uri("/v1/notifications/verify-webhook-signature")
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
            .contentType(MediaType.APPLICATION_JSON)
            .body(envelope)
            .retrieve()
            .toEntity(Map.class);

        assertThat(answer.getStatusCode().value())
            .as("PayPal answers 200 for a forged signature, so the status cannot be the signal")
            .isEqualTo(200);

        assertThat(answer.getBody())
            .as("the refusal lives in the body")
            .containsEntry("verification_status", "FAILURE");
    }

    /**
     * THE ENVELOPE PAYPAL ACCEPTS IS THE ONE PRODUCTION BUILDS, AND PROVING
     * THAT NEEDS THE LOG.
     *
     * `isGenuine` returns false for two completely different reasons and the
     * boolean cannot tell them apart: PayPal answered 200 with FAILURE (the
     * signature was checked and rejected), or the request was MALFORMED, threw
     * on a 4xx, and fell into the catch block. A broken `fieldFor()`, a
     * double-encoded `webhook_event`, a missing webhook id — every one of them
     * produces the second, and `aForgedSignatureIsRefusedByPayPalItself` passes
     * either way. **The first draft of this class claimed to rule that out and
     * did not.**
     *
     * The two paths log different things, so the log is the discriminator: a
     * WARN naming the transmission means PayPal parsed the envelope and checked
     * a signature; an ERROR saying it could not be reached means PayPal never
     * got that far. Asserting on a log line is usually weak — here it is the
     * only observable that separates "refused" from "not understood".
     */
    @Test
    void payPalUnderstandsTheEnvelopeRatherThanRejectingIt() {
        assumeTrue(configured(), "needs PAYPAL_CLIENT_ID/SECRET and a registered PAYPAL_WEBHOOK_ID");

        Logger verifierLog = (Logger) LoggerFactory.getLogger(PayPalWebhookVerifier.class);
        ListAppender<ILoggingEvent> captured = new ListAppender<>();
        captured.start();
        verifierLog.addAppender(captured);

        try {
            PayPalProperties paypal = properties();
            PayPalWebhookVerifier verifier = new PayPalWebhookVerifier(
                RestClient.builder(), new PayPalTokenClient(RestClient.builder(), paypal), paypal);

            assertThat(verifier.isGenuine(forgedHeaders(), EVENT_BODY)).isFalse();

            List<String> errors = captured.list.stream()
                .filter(e -> e.getLevel() == Level.ERROR)
                .map(ILoggingEvent::getFormattedMessage)
                .toList();

            assertThat(errors)
                .as("an ERROR here means the envelope was malformed and PayPal threw, "
                    + "which is a refusal for the wrong reason")
                .isEmpty();

            assertThat(captured.list.stream()
                .filter(e -> e.getLevel() == Level.WARN)
                .map(ILoggingEvent::getFormattedMessage))
                .as("PayPal parsed the envelope and returned a verdict on the signature")
                .anyMatch(message -> message.startsWith("PayPal did not verify a webhook signature"));

        } finally {
            verifierLog.detachAppender(captured);
        }
    }
}
