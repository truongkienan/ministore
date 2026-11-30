package com.ministore.payment;

import com.ministore.payment.config.PayPalProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The PayPal credentials load from configuration — the first half of TASK-104's
 * expected result. The second half, a live sandbox token call, is in
 * `PayPalTokenClientTest`.
 *
 * ---------------------------------------------------------------------------
 * THE TWO HALVES NEED DIFFERENT TREATMENT, AND THAT IS THE DESIGN HERE.
 * ---------------------------------------------------------------------------
 * "Credentials load from configuration" is a property of this repository: it is
 * true or false on every machine, and CI must assert it.
 *
 * "A sandbox token call succeeds" is a property of a PayPal account that only
 * the owner has. `infra/.env` is git-ignored, so **CI has no credentials and
 * never will** — asserting the live call unconditionally would make the build
 * red for everyone except one laptop.
 *
 * So the live call is guarded by an assumption on the real environment variable
 * and SKIPS where it is absent. A skipped test is honest; a test that passes by
 * calling PayPal with `test-client-id` would be asserting nothing while looking
 * green.
 *
 * WHY AN ASSUMPTION RATHER THAN @EnabledIfEnvironmentVariable. The annotation
 * would also skip, but silently and before the class is even considered. An
 * assumption reports "skipped" with the reason attached, so someone running the
 * suite locally and expecting the live check can see why it did not run.
 */
@SpringBootTest
class PayPalCredentialsTest extends AbstractIntegrationTest {

    @Autowired private PayPalProperties paypal;

    // ===================================================================
    //  Half one: the configuration binds. CI asserts this.
    // ===================================================================

    /**
     * The properties class is registered and the yml keys reach it.
     *
     * A `@ConfigurationProperties` record that nothing scans binds nothing and
     * throws nothing — every field is simply null, and the first symptom is a
     * 401 from PayPal with no explanation. `@ConfigurationPropertiesScan` on
     * `PaymentApplication` is what makes this work, and this is what notices if
     * it is ever removed.
     */
    @Test
    void theCredentialsBindFromConfiguration() {
        assertThat(paypal).isNotNull();
        assertThat(paypal.clientId()).isNotBlank();
        assertThat(paypal.clientSecret()).isNotBlank();
        assertThat(paypal.baseUrl()).isNotBlank();
    }

    /**
     * THE DEFAULT IS THE SANDBOX, and that is a safety property rather than a
     * convenience.
     *
     * `base-url` is the only difference between testing and moving real money.
     * If the variable is missing the service must talk to the sandbox, so a
     * misconfigured deployment fails safe instead of attempting real charges.
     */
    @Test
    void theBaseUrlPointsAtTheSandbox() {
        assertThat(paypal.baseUrl()).contains("sandbox");
        assertThat(paypal.isSandbox()).isTrue();
    }

    /**
     * The webhook id is absent until TASK-107, and `isWebhookConfigured` says
     * so rather than leaving a caller to test a string.
     *
     * It matters because verifying a webhook signature without an id is the
     * kind of check that silently passes EVERYTHING if written carelessly. A
     * caller that asks first can refuse outright.
     */
    @Test
    void theWebhookIsNotConfiguredYet() {
        assertThat(paypal.isWebhookConfigured()).isFalse();
    }
}
