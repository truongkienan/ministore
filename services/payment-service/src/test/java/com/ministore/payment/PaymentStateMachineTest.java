package com.ministore.payment;

import com.ministore.payment.domain.Payment;
import com.ministore.payment.domain.PaymentStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * `Payment`'s state transitions, tested directly — TASK-109.
 *
 * ---------------------------------------------------------------------------
 * THESE SIX METHODS HAD NO TEST OF THEIR OWN UNTIL NOW.
 * ---------------------------------------------------------------------------
 * `captureInFull`, `recordPayPalOrder`, `completeCapture`, `awaitSettlement`,
 * `refund` and `fail` accumulated across TASK-103 and TASK-105 to TASK-108, and
 * every one of them was exercised only INCIDENTALLY, through an integration
 * test that happened to drive it down a happy path.
 *
 * That matters because the interesting behaviour is all in the refusals, and a
 * happy path never reaches one. `fail()` declining to overwrite a CAPTURED
 * payment is the difference between a correct ledger and one that records a
 * collected payment as failed; `refund()` capping at `capturedAmount` is the
 * difference between a refund and money invented. Neither had an assertion.
 *
 * ---------------------------------------------------------------------------
 * NO SPRING, NO DATABASE, NO DOCKER.
 * ---------------------------------------------------------------------------
 * `Payment` is a plain object with rules. Testing it through a container would
 * be slower, would need Docker — which was unavailable for most of this phase —
 * and would conflate "the rule is right" with "the mapping is right". The
 * mapping is `PaymentSchemaTest`'s job.
 *
 * **The database CHECK constraints are the other half and are not duplicated
 * here.** `ck_payments_captured_within_amount` and
 * `ck_payments_refunded_within_captured` enforce the same bounds in SQL, and
 * `PaymentSchemaTest` asserts those. This class asserts that the object refuses
 * BEFORE the database has to, so the service gets a usable `false` instead of a
 * constraint violation that poisons its transaction — the failure mode v11.80
 * records at length.
 */
@DisplayName("Payment's state transitions")
class PaymentStateMachineTest {

    private static final BigDecimal AMOUNT = new BigDecimal("125.5000");

    private static Payment pending(String method) {
        return new Payment(UUID.randomUUID(), "MS-2026-0001", UUID.randomUUID(),
            method, "USD", AMOUNT, "key-" + UUID.randomUUID());
    }

    private static Payment captured() {
        Payment payment = pending("PAYPAL");
        payment.completeCapture();
        return payment;
    }

    @Test
    void aNewPaymentStartsPendingWithNothingCollected() {
        Payment payment = pending("COD");

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PENDING);
        assertThat(payment.getCapturedAmount()).isEqualByComparingTo("0");
        assertThat(payment.getRefundedAmount()).isEqualByComparingTo("0");
    }

    // =====================================================================
    //  Capture
    // =====================================================================

    @Nested
    @DisplayName("capture")
    class Capture {

        @Test
        void capturingInFullCollectsTheWholeAmount() {
            Payment payment = pending("COD");

            assertThat(payment.captureInFull()).isTrue();
            assertThat(payment.getStatus()).isEqualTo(PaymentStatus.CAPTURED);
            assertThat(payment.getCapturedAmount()).isEqualByComparingTo(AMOUNT);
        }

        /**
         * A SECOND CAPTURE IS A NO-OP RETURNING false, NOT AN EXCEPTION.
         *
         * Kafka is at-least-once and PayPal's webhooks are too, so a
         * redelivered `OrderDelivered` or `PAYMENT.CAPTURE.COMPLETED` reaches
         * this method again as a matter of course. Throwing would make the
         * normal case look like an error and, inside a transaction, would take
         * the consumer's offset commit with it.
         */
        @Test
        void aSecondCaptureChangesNothingAndSaysSo() {
            Payment payment = pending("COD");
            payment.captureInFull();

            assertThat(payment.captureInFull())
                .as("a redelivery must be a no-op, not an error")
                .isFalse();
            assertThat(payment.getCapturedAmount()).isEqualByComparingTo(AMOUNT);
        }

        @Test
        void completeCaptureIsEquallyIdempotent() {
            Payment payment = pending("PAYPAL");

            assertThat(payment.completeCapture()).isTrue();
            assertThat(payment.completeCapture()).isFalse();
            assertThat(payment.getCapturedAmount()).isEqualByComparingTo(AMOUNT);
        }
    }

    // =====================================================================
    //  The eCheck case — the one that cost the most to get right
    // =====================================================================

    @Nested
    @DisplayName("awaiting settlement")
    class AwaitingSettlement {

        /**
         * AN ECHECK LANDS ON AUTHORIZED, AND **NOT** ON CAPTURED.
         *
         * This is the single most important assertion in the class. PayPal
         * returns 201 with a capture id for a bank-funded payment whose money
         * has not moved, and the funds can still be denied days later.
         * CAPTURED here would mark the order PAID, release it for despatch,
         * and leave nothing to correct the record when the bank refuses.
         *
         * Measured in TASK-105 and resolved by TASK-106's webhook.
         */
        @Test
        void anUnsettledCaptureIsAuthorizedRatherThanCaptured() {
            Payment payment = pending("PAYPAL");

            assertThat(payment.awaitSettlement()).isTrue();
            assertThat(payment.getStatus())
                .as("the payer has committed; the money has NOT landed")
                .isEqualTo(PaymentStatus.AUTHORIZED);
            assertThat(payment.getCapturedAmount())
                .as("nothing is collected until it settles")
                .isEqualByComparingTo("0");
        }

        /** And settling it afterwards is what finally collects the money. */
        @Test
        void settlingAfterwardsCollectsTheAmount() {
            Payment payment = pending("PAYPAL");
            payment.awaitSettlement();

            assertThat(payment.completeCapture()).isTrue();
            assertThat(payment.getStatus()).isEqualTo(PaymentStatus.CAPTURED);
            assertThat(payment.getCapturedAmount()).isEqualByComparingTo(AMOUNT);
        }

        /** A late eCheck notice must never un-collect a settled payment. */
        @Test
        void awaitingSettlementRefusesToUndoACapturedPayment() {
            Payment payment = captured();

            assertThat(payment.awaitSettlement()).isFalse();
            assertThat(payment.getStatus()).isEqualTo(PaymentStatus.CAPTURED);
        }
    }

    // =====================================================================
    //  Failure
    // =====================================================================

    @Nested
    @DisplayName("failure")
    class Failure {

        @Test
        void aPendingPaymentCanFail() {
            Payment payment = pending("PAYPAL");

            assertThat(payment.fail()).isTrue();
            assertThat(payment.getStatus()).isEqualTo(PaymentStatus.FAILED);
        }

        /**
         * FAILING A CAPTURED PAYMENT IS REFUSED, and the reason is money.
         *
         * A late `PAYMENT.CAPTURE.REVERSED` arrives after settlement in the
         * normal course of things. Writing FAILED over CAPTURED would say the
         * money was never collected when it was — the order looks unpaid, the
         * ledger disagrees with the bank, and nothing reconciles it. That case
         * is a refund, which has its own transition.
         */
        @Test
        void failingRefusesToOverwriteACapturedPayment() {
            Payment payment = captured();

            assertThat(payment.fail())
                .as("a reversal after settlement is a refund, not a retroactive failure")
                .isFalse();
            assertThat(payment.getStatus()).isEqualTo(PaymentStatus.CAPTURED);
        }

        @Test
        void failingRefusesToOverwriteARefundedPayment() {
            Payment payment = captured();
            payment.refund(AMOUNT);

            assertThat(payment.fail()).isFalse();
            assertThat(payment.getStatus()).isEqualTo(PaymentStatus.REFUNDED);
        }
    }

    // =====================================================================
    //  Refunds
    // =====================================================================

    @Nested
    @DisplayName("refunds")
    class Refunds {

        @Test
        void aFullRefundMovesTheWholeAmountBack() {
            Payment payment = captured();

            assertThat(payment.refund(AMOUNT)).isTrue();
            assertThat(payment.getStatus()).isEqualTo(PaymentStatus.REFUNDED);
            assertThat(payment.getRefundedAmount()).isEqualByComparingTo(AMOUNT);
        }

        /**
         * PARTIAL REFUNDS ACCUMULATE, because PayPal allows more than one.
         *
         * Setting rather than adding would make a second 20.00 refund leave
         * the total at 20.00, so the shop would have paid out 40.00 and
         * recorded half of it.
         */
        @Test
        void partialRefundsAddUpRatherThanReplacingEachOther() {
            Payment payment = captured();

            assertThat(payment.refund(new BigDecimal("20.00"))).isTrue();
            assertThat(payment.refund(new BigDecimal("30.00"))).isTrue();

            assertThat(payment.getRefundedAmount()).isEqualByComparingTo("50.00");
            assertThat(payment.getStatus())
                .as("REFUNDED on any refund; refundedAmount is what says how much")
                .isEqualTo(PaymentStatus.REFUNDED);
        }

        /**
         * REFUNDING MORE THAN WAS COLLECTED IS REFUSED, which is money
         * invented.
         *
         * `ck_payments_refunded_within_captured` says the same thing in SQL.
         * Refusing here too means the service gets a `false` it can act on
         * rather than a constraint violation that marks its transaction
         * rollback-only — the failure mode v11.80 records.
         */
        @Test
        void refundingMoreThanWasCapturedIsRefused() {
            Payment payment = captured();

            assertThat(payment.refund(AMOUNT.add(new BigDecimal("0.01"))))
                .as("refunding more than was collected would invent money")
                .isFalse();
            assertThat(payment.getRefundedAmount()).isEqualByComparingTo("0");
            assertThat(payment.getStatus()).isEqualTo(PaymentStatus.CAPTURED);
        }

        /** And the cap applies to the TOTAL, not to each refund separately. */
        @Test
        void partialRefundsCannotExceedTheCaptureBetweenThem() {
            Payment payment = captured();
            payment.refund(new BigDecimal("100.00"));

            assertThat(payment.refund(new BigDecimal("30.00")))
                .as("100 + 30 exceeds 125.50, so the second must be refused")
                .isFalse();
            assertThat(payment.getRefundedAmount()).isEqualByComparingTo("100.00");
        }

        /**
         * AN UNCOLLECTED PAYMENT CANNOT BE REFUNDED.
         *
         * Refunding a PENDING or AUTHORIZED payment would record money leaving
         * that never arrived. The eCheck case makes this reachable rather than
         * theoretical: a payment sits AUTHORIZED for days.
         */
        @Test
        void aPaymentThatNeverCollectedCannotBeRefunded() {
            assertThat(pending("PAYPAL").refund(AMOUNT)).isFalse();

            Payment awaiting = pending("PAYPAL");
            awaiting.awaitSettlement();
            assertThat(awaiting.refund(AMOUNT))
                .as("AUTHORIZED means the money has not arrived yet")
                .isFalse();
        }
    }

    // =====================================================================
    //  The PayPal order reference
    // =====================================================================

    @Nested
    @DisplayName("the provider reference")
    class ProviderReference {

        @Test
        void theFirstPayPalOrderIsRecorded() {
            Payment payment = pending("PAYPAL");

            assertThat(payment.recordPayPalOrder("PPORDER-1")).isTrue();
            assertThat(payment.getProviderReference()).isEqualTo("PPORDER-1");
            assertThat(payment.getStatus())
                .as("creating a PayPal order authorises nothing and moves no money")
                .isEqualTo(PaymentStatus.PENDING);
        }

        /**
         * A SECOND ORDER DOES NOT REPLACE THE FIRST.
         *
         * A shopper who reloads the checkout would otherwise strand an
         * approvable PayPal order with nothing pointing at it — and if they
         * then approved the FIRST one, this service would be holding the
         * reference to the second and could never capture what they paid.
         */
        @Test
        void aSecondPayPalOrderIsRefusedSoTheFirstStaysReachable() {
            Payment payment = pending("PAYPAL");
            payment.recordPayPalOrder("PPORDER-1");

            assertThat(payment.recordPayPalOrder("PPORDER-2")).isFalse();
            assertThat(payment.getProviderReference())
                .as("the shopper may already be approving the first one")
                .isEqualTo("PPORDER-1");
        }
    }
}
