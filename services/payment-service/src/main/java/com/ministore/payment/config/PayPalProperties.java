package com.ministore.payment.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The PayPal sandbox application's credentials — TASK-104.
 *
 * ---------------------------------------------------------------------------
 * ENVIRONMENT VARIABLES ONLY, AND THE TASK SAYS SO IN THOSE WORDS: "wire them
 * in through environment variables only, never committed."
 * ---------------------------------------------------------------------------
 * `application.yml` carries `${PAYPAL_CLIENT_ID}` and `${PAYPAL_CLIENT_SECRET}`
 * with **no default**, deliberately. A default would be a credential in the
 * repository, and an empty default would be worse than none: the service would
 * start, every call would fail with 401 from PayPal, and the cause would be
 * invisible until someone read the outgoing request. No default means a missing
 * credential is a startup failure naming the property.
 *
 * `infra/.env` holds the real values and is git-ignored. `EnvExampleCoverageTest`
 * in `common` enforces that both appear in `infra/.env.example` — otherwise a
 * fresh clone would hit exactly the startup failure above with nothing
 * explaining it, which is the defect v11.62 closed for the datasource.
 *
 * ---------------------------------------------------------------------------
 * baseUrl IS A PROPERTY RATHER THAN A CONSTANT, and it is the sandbox/live
 * switch.
 * ---------------------------------------------------------------------------
 * `https://api-m.sandbox.paypal.com` against `https://api-m.paypal.com`. Those
 * two strings are the only difference between testing and moving real money, so
 * it is configuration rather than a flag or a profile: an environment sets one
 * value, and nothing in the code chooses.
 *
 * It DOES carry a default, unlike the credentials, and the default is the
 * SANDBOX. If the variable is missing the service talks to the sandbox and
 * fails safe; defaulting to live would mean a misconfigured deployment
 * attempting real charges.
 *
 * ---------------------------------------------------------------------------
 * THE SETTLEABLE CURRENCIES ARE A PROPERTY OF THE ACCOUNT, AND THEY WERE
 * MEASURED RATHER THAN READ OFF PAYPAL'S DOCUMENTATION.
 * ---------------------------------------------------------------------------
 * `docs/README.md` flagged "which currencies will this account actually settle"
 * as open from Q-007. TASK-104 answered it by posting a minimal order to the
 * sandbox once per currency and reading the status:
 *
 *   USD 125.50  ->  201  CREATED
 *   EUR 125.50  ->  201  CREATED
 *   VND 125     ->  422  CURRENCY_NOT_SUPPORTED
 *   VND 125.50  ->  422  DECIMALS_NOT_SUPPORTED
 *
 * **VND IS NOT SETTLEABLE, AND THE ERROR YOU SEE FIRST IS THE WRONG ONE.** The
 * catalogue stores prices as `125.5000`, so a VND cart reports
 * `DECIMALS_NOT_SUPPORTED` — true of VND in general, since it has no minor unit
 * — and someone acting on that message would round the amount, send `125`, and
 * only then learn the currency is unsupported outright. PayPal validates the
 * decimal rule before the currency rule, so the misleading failure arrives
 * first.
 *
 * That is why the set is configuration and checked HERE instead of being left
 * to PayPal: `isSettleable` lets the caller refuse with a message naming the
 * real problem. It is a property rather than a constant because it belongs to
 * whichever account the credentials identify — a different sandbox or a live
 * account settles a different set, and nothing in the code should assume this
 * one.
 *
 * @param webhookId empty until TASK-107 registers a webhook, because the id is
 *                  issued by PayPal when the listener URL is created and that
 *                  URL is not known until the service is deployed. Blank is the
 *                  honest value, not a placeholder — see `isWebhookConfigured`.
 * @param supportedCurrencies the ISO 4217 codes this account settles, measured
 *                  as above. Defaults to the measured set rather than to empty:
 *                  an empty default would make every currency unsettleable and
 *                  block all payments on a fresh clone.
 * @param timeout   how long to wait for PayPal before giving up — TASK-108.
 *                  **There was no timeout at all before that task**, so a
 *                  PayPal connection that hung held a request thread forever,
 *                  and enough of them would exhaust the pool and take the whole
 *                  service down over one slow upstream. Ten seconds by default:
 *                  long enough that a merely slow capture completes, short
 *                  enough that a shopper is told something before giving up.
 */
@ConfigurationProperties(prefix = "ministore.paypal")
public record PayPalProperties(
    String clientId,
    String clientSecret,
    String baseUrl,
    String webhookId,
    java.util.Set<String> supportedCurrencies,
    java.time.Duration timeout
) {

    /**
     * The timeout to actually use, never null and never zero.
     *
     * A zero or absent `Duration` means "wait forever" to
     * `JdkClientHttpRequestFactory`, which is the exact failure this property
     * exists to prevent — so an unset value falls back to the default rather
     * than disabling the protection.
     */
    public java.time.Duration effectiveTimeout() {
        return timeout == null || timeout.isZero() || timeout.isNegative()
            ? java.time.Duration.ofSeconds(10)
            : timeout;
    }

    /**
     * Whether webhook signature verification can run at all.
     *
     * TASK-107 will need this: verifying a webhook without an id is not merely
     * impossible, it is the kind of check that silently passes everything if
     * written carelessly. A caller that asks first can refuse the webhook
     * outright rather than "verifying" it against nothing.
     */
    public boolean isWebhookConfigured() {
        return webhookId != null && !webhookId.isBlank();
    }

    /** True when pointed at the sandbox rather than at live PayPal. */
    public boolean isSandbox() {
        return baseUrl != null && baseUrl.contains("sandbox");
    }

    /**
     * Whether PayPal will accept a payment in this currency — asked BEFORE the
     * call, so the failure names the real problem.
     *
     * Case-insensitive, because `orders.currency` is populated from the cart,
     * which takes it from a variant the dashboard wrote. Nothing upstream
     * normalises the case, and rejecting a payment over `usd` against `USD`
     * would be an outage caused by a data-entry detail.
     *
     * A null or unknown currency is NOT settleable. Defaulting the other way
     * would hand the question back to PayPal and produce the misleading
     * `DECIMALS_NOT_SUPPORTED` described in the class comment.
     */
    public boolean isSettleable(String currency) {
        if (currency == null || currency.isBlank() || supportedCurrencies == null) {
            return false;
        }
        return supportedCurrencies.stream().anyMatch(currency.trim()::equalsIgnoreCase);
    }
}
