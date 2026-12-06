package com.ministore.payment;

import com.ministore.payment.client.PayPalOrdersClient;
import com.ministore.payment.client.PayPalTokenClient;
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

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A capture is read from the CAPTURE, never from the order around it —
 * TASK-105.
 *
 * ---------------------------------------------------------------------------
 * THIS IS A REAL DEFECT THAT WAS WRITTEN AND THEN CAUGHT.
 * ---------------------------------------------------------------------------
 * `PayPalPaymentService` first decided settlement from `captured.status()` and
 * stored `captured.orderId()` as the provider reference. Both are the ORDER's,
 * and both are wrong:
 *
 * - **The ids differ.** Measured on 2026-11-30: order `2M128002RX1225353`
 *   produced capture `8KV69491X0711710X`. Only the capture can be refunded, so
 *   storing the order id leaves TASK-107's refund path with nothing to call.
 *
 * - **The statuses differ, and this one loses money.** On capture the ORDER
 *   becomes `COMPLETED` whether or not the funds settled. It is the CAPTURE
 *   that carries `PENDING` when the payer funded from a bank account, which
 *   PayPal treats as an eCheck. A `settled` check reading the order would mark
 *   an unsettled payment as paid, release the order for despatch, and leave
 *   nothing to correct when the money is denied days later.
 *
 * The irony worth keeping: `PayPalPaymentService`'s class comment warned about
 * exactly this failure while the code three methods below committed it.
 *
 * ---------------------------------------------------------------------------
 * THE PAYLOADS ARE THE MEASURED ONES.
 * ---------------------------------------------------------------------------
 * The settled case reproduces the structure of the real capture above, read
 * back from PayPal with a `GET`. The eCheck case is the same structure with the
 * capture status and `status_details` PayPal documents for a bank-funded
 * payment — it cannot be produced on demand, because it needs a payer choosing
 * a bank at a checkout no test can drive.
 *
 * No credentials and no Docker, so both run in CI.
 */
@DisplayName("a capture is read from the capture, not the order")
class PayPalCaptureShapeTest {

    private static final String SANDBOX = "https://api-m.sandbox.paypal.com";

    /** The real shape: order COMPLETED, capture COMPLETED, different ids. */
    private static final String SETTLED = """
        {"id":"2M128002RX1225353","status":"COMPLETED","purchase_units":[
          {"reference_id":"manual-check-1796050324","payments":{"captures":[
            {"id":"8KV69491X0711710X","status":"COMPLETED","final_capture":true,
             "amount":{"currency_code":"USD","value":"125.50"}}]}}]}
        """;

    /** The dangerous shape: order COMPLETED, capture PENDING on an eCheck. */
    private static final String ECHECK = """
        {"id":"2M128002RX1225353","status":"COMPLETED","purchase_units":[
          {"reference_id":"manual-check-1796050324","payments":{"captures":[
            {"id":"8KV69491X0711710X","status":"PENDING","final_capture":true,
             "status_details":{"reason":"ECHECK"},
             "amount":{"currency_code":"USD","value":"125.50"}}]}}]}
        """;

    private static PayPalOrdersClient clientReturning(String json) {
        PayPalProperties paypal = new PayPalProperties(
            "stub-id", "stub-secret", SANDBOX, "", Set.of("USD", "EUR"), java.time.Duration.ofSeconds(10));

        /* The token call and the capture call both go through this. */
        RestClient.Builder builder = RestClient.builder()
            .requestFactory((uri, method) -> new StubRequest(uri, method, json));

        return new PayPalOrdersClient(builder,
            new PayPalTokenClient(builder, paypal), paypal);
    }

    /**
     * THE CAPTURE ID IS STORED, NOT THE ORDER ID.
     *
     * Asserted as a difference rather than as a literal, because equality with
     * `8KV69491X0711710X` would also pass if the code returned the order id and
     * someone later made the fixture's two ids the same by accident.
     */
    @Test
    void theCaptureIdIsTakenFromTheCaptureAndDiffersFromTheOrderId() {
        var captured = clientReturning(SETTLED).captureOrder("2M128002RX1225353");

        assertThat(captured.capture()).isPresent();
        assertThat(captured.capture().orElseThrow().captureId())
            .as("a refund is issued against the CAPTURE, so this must not be the order id")
            .isEqualTo("8KV69491X0711710X")
            .isNotEqualTo(captured.orderId());
    }

    /** A card payment settles immediately, with no status_details to explain. */
    @Test
    void aSettledCaptureIsSettled() {
        var detail = clientReturning(SETTLED).captureOrder("2M128002RX1225353")
            .capture().orElseThrow();

        assertThat(detail.isSettled()).isTrue();
        assertThat(detail.statusDetails())
            .as("nothing to explain when the money arrived")
            .isEmpty();
    }

    /**
     * AN ECHECK IS NOT SETTLED, THOUGH THE ORDER SAYS COMPLETED.
     *
     * The assertion on the order status is the point of this test: it is
     * `COMPLETED` here, so any code reading it would call this paid.
     */
    @Test
    void anEcheckIsNotSettledEvenThoughTheOrderSaysCompleted() {
        var captured = clientReturning(ECHECK).captureOrder("2M128002RX1225353");

        assertThat(captured.status())
            .as("the ORDER says COMPLETED - this is what makes the defect so easy to write")
            .isEqualTo("COMPLETED");

        var detail = captured.capture().orElseThrow();
        assertThat(detail.isSettled())
            .as("the money has NOT arrived; a bank can still deny it days later")
            .isFalse();
        assertThat(detail.statusDetails()).contains("ECHECK");
    }

    /** A create response has no payments at all, and that must not throw. */
    @Test
    void aCreateResponseHasNoCapture() {
        String created = """
            {"id":"6PG51021EJ846040R","status":"PAYER_ACTION_REQUIRED","links":[
              {"href":"https://www.sandbox.paypal.com/checkoutnow?token=6PG51021EJ846040R",
               "rel":"payer-action","method":"GET"}]}
            """;

        var order = clientReturning(created).captureOrder("6PG51021EJ846040R");

        assertThat(order.capture()).isEmpty();
        assertThat(order.approvalLink())
            .as("and the payer-action link is still found, which is the other measured trap")
            .isPresent();
    }

    /** Answers the token endpoint with a token and everything else with {@code json}. */
    private record StubRequest(URI uri, HttpMethod method, String json)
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
            String body = uri.getPath().endsWith("/oauth2/token")
                ? "{\"access_token\":\"stub-token\",\"expires_in\":32000}"
                : json;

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
