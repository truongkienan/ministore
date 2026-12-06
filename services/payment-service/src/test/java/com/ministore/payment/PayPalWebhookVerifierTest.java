package com.ministore.payment;

import com.ministore.payment.client.PayPalTokenClient;
import com.ministore.payment.client.PayPalWebhookVerifier;
import com.ministore.payment.config.PayPalProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpRequest;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.mock.http.client.MockClientHttpResponse;
import org.springframework.web.client.RestClient;

import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The verifier fails closed — TASK-106's "an unsigned or tampered webhook is
 * rejected", tested on the class that actually decides it.
 *
 * ---------------------------------------------------------------------------
 * THIS IS THE ONE PLACE THE VERIFIER IS NOT MOCKED, AND THAT IS THE DESIGN.
 * ---------------------------------------------------------------------------
 * `PayPalWebhookApiTest` replaces it with a `@MockitoBean`, because a genuine
 * signature can only be produced by PayPal with a private key nobody here
 * holds. That makes the endpoint's half testable and leaves the verifier's own
 * behaviour unasserted — so it is asserted here. A verifier that began
 * returning true unconditionally would pass every test in that class and fail
 * these.
 *
 * ---------------------------------------------------------------------------
 * THE STUB SAYS **SUCCESS**, AND THAT IS WHAT MAKES THESE TESTS MEAN ANYTHING.
 * ---------------------------------------------------------------------------
 * The first version of this class pointed at an unroutable host and asserted
 * `false`. **A break probe removed the no-webhook-id guard and the missing-
 * header guard and caught neither** — because without the guard the code fell
 * through to a network call that failed, and a failed call also returns false.
 * Every test passed for the wrong reason, which is precisely the vacuous
 * assertion this project keeps rediscovering.
 *
 * So the stub answers `{"verification_status":"SUCCESS"}` to anything that
 * reaches it. Now a guard that stops working does not merely take a different
 * route to `false` — it reaches the stub and returns **true**, and the test
 * fails. The request counter makes the same point directly: these refusals
 * must happen without PayPal being asked at all.
 */
@DisplayName("the PayPal webhook verifier fails closed")
class PayPalWebhookVerifierTest {

    private static final String BODY = "{\"id\":\"WH-1\",\"event_type\":\"X\"}";

    /** Counts verification requests, and would approve any that arrived. */
    private final AtomicInteger verifyCalls = new AtomicInteger();

    private PayPalWebhookVerifier verifier(String webhookId) {
        PayPalProperties paypal = new PayPalProperties(
            "id", "secret", "https://api-m.sandbox.paypal.com", webhookId, Set.of("USD"), java.time.Duration.ofSeconds(10));

        RestClient.Builder builder = RestClient.builder()
            .requestFactory((uri, method) -> new ApprovingStub(uri, method, verifyCalls));

        return new PayPalWebhookVerifier(builder,
            new PayPalTokenClient(builder, paypal), paypal);
    }

    /** All five headers PayPal signs with, lower-cased as the controller sends them. */
    private static Map<String, String> completeHeaders() {
        Map<String, String> headers = new HashMap<>();
        headers.put("paypal-auth-algo", "SHA256withRSA");
        headers.put("paypal-cert-url", "https://api.sandbox.paypal.com/v1/notifications/certs/x");
        headers.put("paypal-transmission-id", "abc-123");
        headers.put("paypal-transmission-sig", "c2lnbmF0dXJl");
        headers.put("paypal-transmission-time", "2026-12-06T04:00:00Z");
        return headers;
    }

    /**
     * NO WEBHOOK ID MEANS REFUSE EVERYTHING, WITHOUT ASKING PAYPAL.
     *
     * This is today's real state: `PAYPAL_WEBHOOK_ID` is blank until a listener
     * is registered. TASK-104's `isWebhookConfigured` was written with a comment
     * warning that verifying without an id "is the kind of check that silently
     * passes EVERYTHING if written carelessly" — this is the test that it does
     * not, and the stub would hand back SUCCESS if the guard ever stopped
     * running.
     */
    @Test
    void withNoWebhookIdEveryWebhookIsRefusedWithoutCallingPayPal() {
        assertThat(verifier("").isGenuine(completeHeaders(), BODY))
            .as("an unconfigured verifier must refuse, even though PayPal would say yes")
            .isFalse();

        assertThat(verifyCalls)
            .as("it must not even ask: there is no id to ask with")
            .hasValue(0);
    }

    @Test
    void aNullWebhookIdIsAlsoRefused() {
        assertThat(verifier(null).isGenuine(completeHeaders(), BODY)).isFalse();
        assertThat(verifyCalls).hasValue(0);
    }

    /**
     * EACH MISSING HEADER IS A REFUSAL, asserted one at a time.
     *
     * Individually rather than as a batch: a verifier checking four of the five
     * would pass a single "some header missing" test while leaving one header
     * forgeable, and that is exactly the gap worth closing.
     */
    @Test
    void anyMissingTransmissionHeaderIsRefusedWithoutCallingPayPal() {
        for (String header : new String[]{"paypal-auth-algo", "paypal-cert-url",
            "paypal-transmission-id", "paypal-transmission-sig", "paypal-transmission-time"}) {

            Map<String, String> headers = completeHeaders();
            headers.remove(header);

            assertThat(verifier("WH-ID").isGenuine(headers, BODY))
                .as("%s is missing, so the signature cannot be checked", header)
                .isFalse();
        }

        assertThat(verifyCalls)
            .as("an incomplete signature is refused here, not forwarded to PayPal")
            .hasValue(0);
    }

    /** A blank header is as unusable as an absent one. */
    @Test
    void aBlankTransmissionHeaderIsRefused() {
        Map<String, String> headers = completeHeaders();
        headers.put("paypal-transmission-sig", "   ");

        assertThat(verifier("WH-ID").isGenuine(headers, BODY)).isFalse();
        assertThat(verifyCalls).hasValue(0);
    }

    @Test
    void anEmptyBodyIsRefused() {
        assertThat(verifier("WH-ID").isGenuine(completeHeaders(), "")).isFalse();
        assertThat(verifier("WH-ID").isGenuine(completeHeaders(), null)).isFalse();
        assertThat(verifyCalls).hasValue(0);
    }

    /**
     * AND WHEN EVERYTHING IS PRESENT, IT DOES ASK — AND BELIEVES THE ANSWER.
     *
     * The positive case, which the tests above need in order to mean anything:
     * if this returned false too, every assertion in this class would hold for
     * a verifier that simply never worked.
     */
    @Test
    void aCompleteSignatureIsForwardedToPayPalAndAccepted() {
        assertThat(verifier("WH-ID").isGenuine(completeHeaders(), BODY))
            .as("PayPal said SUCCESS, so this is genuine")
            .isTrue();

        assertThat(verifyCalls).as("exactly one verification call").hasValue(1);
    }

    /**
     * AN UNREACHABLE PAYPAL IS A REFUSAL, NOT AN EXCEPTION.
     *
     * Returning false rather than throwing matters because an exception becomes
     * a 500, and **PayPal retries a 500** — an outage on the verification
     * endpoint would turn into a redelivery storm against an endpoint that
     * still cannot verify anything.
     */
    @Test
    void anUnreachablePayPalIsARefusalRatherThanAnException() {
        PayPalProperties paypal = new PayPalProperties(
            "id", "secret", "https://paypal.invalid", "WH-ID", Set.of("USD"), java.time.Duration.ofSeconds(10));

        PayPalWebhookVerifier unreachable = new PayPalWebhookVerifier(
            RestClient.builder(),
            new PayPalTokenClient(RestClient.builder(), paypal), paypal);

        assertThat(unreachable.isGenuine(completeHeaders(), BODY))
            .as("no exception may escape; PayPal retries a 500")
            .isFalse();
    }

    /**
     * A stub PayPal that issues tokens and approves every signature it is
     * shown.
     *
     * Approving rather than refusing is the point — see the class comment. A
     * refusing stub would let every guard be deleted with the tests still
     * green.
     */
    private record ApprovingStub(URI uri, HttpMethod method, AtomicInteger verifyCalls)
        implements ClientHttpRequest {

        @Override
        public HttpHeaders getHeaders() {
            return new HttpHeaders();
        }

        @Override
        public OutputStream getBody() {
            return OutputStream.nullOutputStream();
        }

        @Override
        public HttpMethod getMethod() {
            return method;
        }

        @Override
        public URI getURI() {
            return uri;
        }

        @Override
        public Map<String, Object> getAttributes() {
            return new HashMap<>();
        }

        @Override
        public ClientHttpResponse execute() {
            String body;
            if (uri.getPath().endsWith("/oauth2/token")) {
                body = "{\"access_token\":\"stub-token\",\"expires_in\":32000}";
            } else {
                verifyCalls.incrementAndGet();
                body = "{\"verification_status\":\"SUCCESS\"}";
            }

            return new MockClientHttpResponse(
                body.getBytes(StandardCharsets.UTF_8), HttpStatus.OK) {
                @Override
                public HttpHeaders getHeaders() {
                    HttpHeaders headers = new HttpHeaders();
                    headers.setContentType(MediaType.APPLICATION_JSON);
                    return headers;
                }
            };
        }
    }
}
