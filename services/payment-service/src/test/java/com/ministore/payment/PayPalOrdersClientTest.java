package com.ministore.payment;

import com.ministore.common.exception.BadRequestException;
import com.ministore.common.exception.ConflictException;
import com.ministore.payment.client.PayPalOrdersClient;
import com.ministore.payment.client.PayPalTokenClient;
import com.ministore.payment.config.PayPalProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * A sandbox order can be created and the approval link found — TASK-105's
 * create half, against the real PayPal.
 *
 * ---------------------------------------------------------------------------
 * WHAT THIS CAN AND CANNOT PROVE, STATED UP FRONT.
 * ---------------------------------------------------------------------------
 * TASK-105's expected result is "a sandbox payment can be created, approved in
 * the browser, and captured". **The middle step is a human in a browser signing
 * into a sandbox payer account**, which no automated test can perform — so this
 * asserts creation and the two failure modes around capture, and the approved
 * capture belongs to **TASK-109's manual sandbox checklist**, which the plan
 * already requires in those words.
 *
 * That is the same two-halves split TASK-104 used, and it is honest where
 * asserting an end-to-end capture would not be.
 *
 * It skips without credentials, for the reason `PayPalTokenClientTest` records:
 * `infra/.env` is git-ignored, so CI has none and never will.
 */
@DisplayName("a PayPal sandbox order can be created")
class PayPalOrdersClientTest {

    private static final String SANDBOX = "https://api-m.sandbox.paypal.com";
    private static final String RETURN_URL = "http://localhost:4200/checkout/paypal/return";
    private static final String CANCEL_URL = "http://localhost:4200/checkout/paypal/cancel";

    private static PayPalOrdersClient client(Set<String> currencies) {
        String id = System.getenv("PAYPAL_CLIENT_ID");
        String secret = System.getenv("PAYPAL_CLIENT_SECRET");
        assumeTrue(id != null && !id.isBlank() && secret != null && !secret.isBlank(),
            "PAYPAL_CLIENT_ID / PAYPAL_CLIENT_SECRET are not in the environment, so the live "
                + "sandbox calls are skipped. Run `set -a && source infra/.env && set +a` to "
                + "exercise them. CI has no credentials by design.");

        PayPalProperties paypal = new PayPalProperties(id, secret, SANDBOX, "", currencies, java.time.Duration.ofSeconds(10));
        return new PayPalOrdersClient(RestClient.builder(),
            new PayPalTokenClient(RestClient.builder(), paypal), paypal);
    }

    private static PayPalOrdersClient client() {
        return client(Set.of("USD", "EUR"));
    }

    /**
     * TASK-105's create half, and **the assertion that matters is the link**.
     *
     * Because `experience_context` is sent, PayPal names the approval link
     * `payer-action` rather than the `approve` almost every example shows — see
     * `PayPalOrdersClient`. A client looking only for `approve` gets an empty
     * Optional here and a checkout that redirects nowhere, with no error.
     */
    @Test
    void anOrderIsCreatedWithAnApprovalLinkThePayerCanBeSentTo() {
        var order = client().createOrder(UUID.randomUUID().toString(),
            new BigDecimal("125.50"), "USD", RETURN_URL, CANCEL_URL);

        assertThat(order.orderId()).isNotBlank();
        assertThat(order.status())
            .as("sending experience_context yields PAYER_ACTION_REQUIRED, not CREATED")
            .isEqualTo("PAYER_ACTION_REQUIRED");

        assertThat(order.approvalLink())
            .as("the payer has nowhere to go without this, and it is NOT called `approve` "
                + "when experience_context is sent")
            .isPresent();
        assertThat(order.approvalLink().orElseThrow())
            .startsWith("https://www.sandbox.paypal.com/checkoutnow?token=");

        assertThat(order.rawResponse())
            .as("the whole body is kept for payment_transactions.provider_response")
            .contains(order.orderId());
    }

    /**
     * CAPTURING BEFORE APPROVAL IS A CONFLICT, NOT A 503.
     *
     * Measured as HTTP 422 `ORDER_NOT_APPROVED`. The distinction is the point:
     * an `UpstreamUnavailableException` would tell the shopper to try again
     * later, when the actual remedy is to go and approve the payment. PayPal is
     * working perfectly in this scenario.
     */
    @Test
    void capturingAnUnapprovedOrderIsAConflictRatherThanAnOutage() {
        PayPalOrdersClient paypal = client();
        var order = paypal.createOrder(UUID.randomUUID().toString(),
            new BigDecimal("125.50"), "USD", RETURN_URL, CANCEL_URL);

        assertThatThrownBy(() -> paypal.captureOrder(order.orderId()))
            .isInstanceOf(ConflictException.class)
            .hasMessageContaining("not been approved");
    }

    /**
     * AN UNSETTLEABLE CURRENCY IS REFUSED WITHOUT CALLING PAYPAL AT ALL.
     *
     * This runs everywhere, credentials or not — it must not reach the network,
     * and that is half of what it asserts. The reason is in `PayPalProperties`:
     * PayPal's own refusal for VND names the wrong problem first.
     */
    @Test
    void anUnsettleableCurrencyIsRefusedBeforeTheCall() {
        PayPalProperties paypal = new PayPalProperties(
            "unused-id", "unused-secret", "https://paypal.invalid", "", Set.of("USD"), java.time.Duration.ofSeconds(10));

        /*
         * A deliberately unroutable base URL: if this ever DID call out, the
         * failure would be an UpstreamUnavailableException rather than the
         * BadRequestException asserted here, so the test cannot pass by
         * accidentally reaching the network.
         */
        PayPalOrdersClient client = new PayPalOrdersClient(RestClient.builder(),
            new PayPalTokenClient(RestClient.builder(), paypal), paypal);

        assertThatThrownBy(() -> client.createOrder("ref",
            new BigDecimal("125.50"), "VND", RETURN_URL, CANCEL_URL))
            .isInstanceOf(BadRequestException.class)
            .hasMessageContaining("VND");
    }
}
