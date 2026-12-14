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
import static org.assertj.core.api.Assertions.assertThatCode;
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

        /*
         * THIS ASSERTION USED TO BE `contains(order.orderId())` ALONE, AND THAT
         * IS EXACTLY WHY TASK-184's THIRD DEFECT SURVIVED.
         *
         * `String.valueOf(map)` - Java's `{id=5O1..., status=CREATED}` - also
         * contains the order id, so the old assertion passed for a value that
         * is not JSON at all. `provider_response` is a JSONB column, so every
         * order creation died at the INSERT with `invalid input syntax for type
         * json`, surfacing as a 409 that named nothing.
         *
         * Assert the PROPERTY the column requires, not a substring that happens
         * to appear in both the right answer and the wrong one.
         */
        assertThat(order.rawResponse())
            .as("the whole body is kept for payment_transactions.provider_response")
            .contains(order.orderId());
        assertThatCode(() -> new tools.jackson.databind.ObjectMapper()
                .readTree(order.rawResponse()))
            .as("provider_response is JSONB: a Java Map toString is not JSON and the "
                + "INSERT rejects it")
            .doesNotThrowAnyException();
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

    /**
     * A SCALE-4 AMOUNT IS WHAT THIS SYSTEM ACTUALLY HOLDS, AND IT USED TO BE
     * UNCHARGEABLE.
     *
     * TASK-184, running E2E-02 end to end for the first time: a USD 25 order
     * was refused `422 DECIMAL_PRECISION`, because money is stored here at
     * scale 4 and the client sent `amount.toPlainString()` - `"25.0000"` -
     * where USD settles at two decimal places. **No PayPal payment could be
     * created at all.**
     *
     * THE EXISTING COVERAGE LOOKED LIKE IT COVERED THIS AND DID NOT. v11.74
     * measured USD against PayPal with `125.50` typed by hand, and the test
     * above still does - already two decimals, so it proves the CURRENCY
     * settles and says nothing about the SCALE this client transmits. Hence
     * this test uses the shape a real `payments.amount` has, and it is the
     * only one here that would have failed before the fix.
     */
    @Test
    void anAmountStoredAtScaleFourIsChargeableInUsd() {
        var order = client().createOrder(UUID.randomUUID().toString(),
            new BigDecimal("25.0000"), "USD", RETURN_URL, CANCEL_URL);

        assertThat(order.orderId())
            .as("25.0000 must reach PayPal as 25.00, not be refused as DECIMAL_PRECISION")
            .isNotBlank();
        assertThat(order.status()).isEqualTo("PAYER_ACTION_REQUIRED");
    }

    /**
     * AN AMOUNT THAT CANNOT BE CHARGED EXACTLY IS REFUSED, NEVER ROUNDED.
     *
     * The scaling uses `RoundingMode.UNNECESSARY`, and that choice is the
     * substance of the fix rather than a detail of it. `HALF_UP` would let
     * USD 25.0050 be charged as 25.01 with nothing said, so the shopper pays
     * an amount the order does not record and the two disagree for ever -
     * silently, which is the worst property a money bug can have.
     *
     * No amount this system can produce today reaches that branch, since
     * prices are entered at two decimals. The test exists because that is a
     * fact about today's data and not an invariant anything enforces.
     */
    @Test
    void anAmountThatCannotBeChargedExactlyIsRefusedRatherThanRounded() {
        PayPalProperties paypal = new PayPalProperties(
            "unused-id", "unused-secret", "https://paypal.invalid", "", Set.of("USD"), java.time.Duration.ofSeconds(10));

        // Unroutable on purpose, exactly as the test above: reaching the network
        // would raise UpstreamUnavailableException instead, so this cannot pass
        // by accident.
        PayPalOrdersClient client = new PayPalOrdersClient(RestClient.builder(),
            new PayPalTokenClient(RestClient.builder(), paypal), paypal);

        assertThatThrownBy(() -> client.createOrder("ref",
            new BigDecimal("25.0050"), "USD", RETURN_URL, CANCEL_URL))
            .isInstanceOf(BadRequestException.class)
            .hasMessageContaining("25.0050")
            .hasMessageContaining("USD");
    }
}
