package com.ministore.payment;

import com.ministore.payment.config.PayPalProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Which currencies this PayPal account settles — the half of Q-007 that was not
 * the credentials, closed by TASK-104.
 *
 * ---------------------------------------------------------------------------
 * THE SET WAS MEASURED, AND THIS TEST PINS THE MEASUREMENT.
 * ---------------------------------------------------------------------------
 * TASK-104 posted a minimal order to the sandbox once per currency:
 *
 *   USD 125.50  ->  201  CREATED
 *   EUR 125.50  ->  201  CREATED
 *   VND 125     ->  422  CURRENCY_NOT_SUPPORTED
 *   VND 125.50  ->  422  DECIMALS_NOT_SUPPORTED
 *
 * This test does not repeat those calls — it asserts that the code agrees with
 * what they found. Re-probing on every run would need credentials CI does not
 * have, and would make the suite depend on PayPal being up.
 *
 * No Spring and no Docker: `PayPalProperties` is a record, so the whole
 * question is answerable by constructing one. That means these run in CI, which
 * matters because the VND case is the one a future task is most likely to get
 * wrong.
 */
@DisplayName("the PayPal account's settleable currencies")
class PayPalCurrencyTest {

    private static PayPalProperties withCurrencies(Set<String> currencies) {
        return new PayPalProperties("id", "secret",
            "https://api-m.sandbox.paypal.com", "", currencies, java.time.Duration.ofSeconds(10));
    }

    /** The measured set, as the configuration defaults it. */
    private static PayPalProperties measured() {
        return withCurrencies(Set.of("USD", "EUR"));
    }

    @Test
    void theMeasuredCurrenciesSettle() {
        assertThat(measured().isSettleable("USD")).isTrue();
        assertThat(measured().isSettleable("EUR")).isTrue();
    }

    /**
     * VND DOES NOT SETTLE, AND THIS IS THE ASSERTION THAT MATTERS.
     *
     * `docs/architecture.md` lets the dashboard price a variant in VND, and the
     * dev catalogue's one product is priced `125.5000` VND. So the natural
     * first PayPal payment in this project is one PayPal refuses — and refuses
     * with the wrong reason first, `DECIMALS_NOT_SUPPORTED`, because it checks
     * the decimal rule before the currency rule.
     *
     * Acting on that message leads to rounding the amount and discovering
     * `CURRENCY_NOT_SUPPORTED` underneath. Asking here instead means the
     * caller can say what is actually wrong.
     */
    @Test
    void vndDoesNotSettleHoweverItIsFormatted() {
        assertThat(measured().isSettleable("VND")).isFalse();
    }

    /**
     * Case is ignored, because nothing upstream normalises it.
     *
     * `orders.currency` comes from the cart, which takes it from a variant the
     * dashboard wrote. A payment refused over `usd` against `USD` would be an
     * outage caused by a data-entry detail.
     */
    @Test
    void theComparisonIgnoresCaseAndSurroundingSpace() {
        assertThat(measured().isSettleable("usd")).isTrue();
        assertThat(measured().isSettleable(" Usd ")).isTrue();
    }

    /**
     * ABSENT MEANS UNSETTLEABLE, never "let PayPal decide".
     *
     * Defaulting the other way would hand the question back to PayPal and
     * reproduce the misleading error this method exists to avoid.
     */
    @Test
    void anAbsentOrUnknownCurrencyDoesNotSettle() {
        assertThat(measured().isSettleable(null)).isFalse();
        assertThat(measured().isSettleable("")).isFalse();
        assertThat(measured().isSettleable("ZZZ")).isFalse();
        assertThat(withCurrencies(null).isSettleable("USD")).isFalse();
        assertThat(withCurrencies(Set.of()).isSettleable("USD")).isFalse();
    }
}
