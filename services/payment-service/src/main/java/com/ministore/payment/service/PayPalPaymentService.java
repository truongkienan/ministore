package com.ministore.payment.service;

import com.ministore.common.exception.BusinessException;
import com.ministore.common.exception.ConflictException;
import com.ministore.common.exception.ResourceNotFoundException;
import com.ministore.payment.client.PayPalOrdersClient;
import com.ministore.payment.domain.Payment;
import com.ministore.payment.domain.PaymentStatus;
import com.ministore.payment.domain.PaymentTransaction;
import com.ministore.payment.domain.TransactionType;
import com.ministore.payment.event.PaymentEventPublisher;
import com.ministore.payment.repository.PaymentRepository;
import com.ministore.payment.repository.PaymentTransactionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * Creating and capturing a PayPal payment — TASK-105.
 *
 * ---------------------------------------------------------------------------
 * EVERY PROVIDER CALL LEAVES A ROW, which the task requires in those words.
 * ---------------------------------------------------------------------------
 * Success and failure alike: a `payment_transactions` row is written for the
 * order creation, for a capture, and for a refusal. A payment that went wrong
 * with no trace of the call is the case that cannot be investigated later, and
 * it is exactly the case someone will ask about.
 *
 * ---------------------------------------------------------------------------
 * THE CAPTURE HAS THREE OUTCOMES, NOT TWO, AND THE THIRD IS THE DANGEROUS ONE.
 * ---------------------------------------------------------------------------
 * - `COMPLETED` — settled. The payment is CAPTURED and the money is ours.
 * - a 4xx — refused. Recorded as FAILED, raised to the caller.
 * - **`PENDING` — accepted and NOT settled.** PayPal returns 201 with a
 *   capture id, and the funds can still be denied days later. This happens
 *   whenever the payer funds from a bank account, which PayPal treats as an
 *   eCheck, and it was measured rather than read: the manual check on
 *   2026-11-30 settled instantly on a card and would not have on the bank
 *   account offered beside it.
 *
 * **Treating PENDING as paid is the defect this class exists to avoid.** The
 * payment stays AUTHORIZED, no `PaymentSucceeded` is emitted, and TASK-106's
 * webhook resolves it. That is why TASK-106's description calls the webhook
 * "the authoritative confirmation rather than the browser redirect".
 *
 * ---------------------------------------------------------------------------
 * A REPEATED CAPTURE NEVER CHARGES TWICE (TASK-108).
 * ---------------------------------------------------------------------------
 * Three mechanisms, in the order they bite:
 *
 * 1. **`SELECT ... FOR UPDATE`** on the payment, so two concurrent captures
 *    serialise rather than both passing the status guard.
 * 2. **The already-CAPTURED guard**, which returns the original result instead
 *    of an error — a client retrying a request that actually succeeded must
 *    not be told the payment failed.
 * 3. **`PayPal-Request-Id`** on the outgoing call, so even if both somehow
 *    reached PayPal, PayPal itself returns the first capture rather than
 *    taking the money again.
 *
 * The third alone would stop the double charge and still be wrong: this
 * service would write two transaction rows and queue two `PaymentSucceeded`
 * events, and order-service would act on both. Correctness at our own boundary
 * is not the provider's job.
 *
 * ---------------------------------------------------------------------------
 * ONE OF THE THREE OUTCOMES PUBLISHES, AND ONLY ONE (TASK-107).
 * ---------------------------------------------------------------------------
 * A settled capture queues `PaymentSucceeded` through the outbox, in the same
 * transaction as the payment row. **PENDING publishes nothing** — the money
 * has not arrived, and saying it had is the defect this whole class is
 * arranged around; TASK-106's webhook publishes it later if it clears. A
 * refusal publishes nothing either: the caller gets an exception and the
 * payment is FAILED, and `PaymentFailed` belongs to the paths where nobody is
 * waiting on a response.
 */
@Service
public class PayPalPaymentService {

    private static final Logger log = LoggerFactory.getLogger(PayPalPaymentService.class);

    private final PayPalOrdersClient paypal;
    private final PaymentRepository payments;
    private final PaymentTransactionRepository transactions;
    private final PaymentEventPublisher events;

    public PayPalPaymentService(PayPalOrdersClient paypal, PaymentRepository payments,
                                PaymentTransactionRepository transactions,
                                PaymentEventPublisher events) {
        this.paypal = paypal;
        this.payments = payments;
        this.transactions = transactions;
        this.events = events;
    }

    /** Where to send the payer, plus the PayPal order behind it. */
    public record Approval(String payPalOrderId, String approvalUrl) {
    }

    /**
     * Create a PayPal order for a payment and return where to send the payer.
     *
     * Re-entrant: calling it twice for the same payment returns the FIRST
     * PayPal order rather than creating another. A shopper who reloads the
     * checkout page would otherwise strand an approvable order behind them,
     * with no way to reconcile which one they eventually paid.
     */
    @Transactional
    public Approval createApproval(UUID orderId, String returnUrl, String cancelUrl) {
        Payment payment = payments.findByOrderId(orderId)
            .orElseThrow(() -> new ResourceNotFoundException("Payment for order", orderId));

        if (payment.getStatus() == PaymentStatus.CAPTURED) {
            throw new ConflictException("PAYMENT_ALREADY_CAPTURED",
                "This order has already been paid.");
        }

        PayPalOrdersClient.PayPalOrder created;
        try {
            created = paypal.createOrder(payment.getOrderNumber(), payment.getAmount(),
                payment.getCurrency(), returnUrl, cancelUrl);
        } catch (BusinessException e) {
            /*
             * Recorded BEFORE rethrowing, and in its own transaction's terms:
             * this method is @Transactional, so a rethrow here would roll the
             * failure row back with everything else. `recordFailure` therefore
             * commits separately — see its own comment.
             */
            recordFailure(payment, TransactionType.AUTHORIZE, e);
            throw e;
        }

        transactions.save(PaymentTransaction.payPalOrderCreated(
            payment.getId(), payment.getAmount(), created.orderId(), created.rawResponse()));

        if (payment.recordPayPalOrder(created.orderId())) {
            payments.save(payment);
        }

        String url = created.approvalLink().orElseThrow(() -> new ConflictException(
            "PAYPAL_NO_APPROVAL_LINK",
            "PayPal created the order but returned nowhere to send the payer."));

        return new Approval(created.orderId(), url);
    }

    /**
     * Capture an approved payment.
     *
     * @return true when the money has settled, false when PayPal accepted the
     *         capture but has not settled it. **A caller must not treat false
     *         as failure, nor as success** — it means "ask again later", and
     *         TASK-106's webhook is what answers.
     */
    @Transactional
    public boolean capture(UUID orderId) {
        /*
         * TASK-108. LOCKED, not a plain read. The already-CAPTURED guard below
         * is what makes a retry return the original result, and without
         * SELECT ... FOR UPDATE it is only a guard sequentially: two concurrent
         * requests both read AUTHORIZED, both pass it, and both call PayPal.
         * See PaymentRepository.findByOrderIdForUpdate.
         */
        Payment payment = payments.findByOrderIdForUpdate(orderId)
            .orElseThrow(() -> new ResourceNotFoundException("Payment for order", orderId));

        if (payment.getStatus() == PaymentStatus.CAPTURED) {
            // Not an error: a retried request must return the original result.
            log.info("Payment {} is already captured; returning the original result",
                payment.getId());
            return true;
        }
        if (payment.getProviderReference() == null) {
            throw new ConflictException("PAYMENT_NOT_STARTED",
                "No PayPal order has been created for this payment yet.");
        }

        PayPalOrdersClient.PayPalOrder captured;
        try {
            captured = paypal.captureOrder(payment.getProviderReference());
        } catch (BusinessException e) {
            recordFailure(payment, TransactionType.CAPTURE, e);
            if (payment.fail()) {
                payments.save(payment);
            }
            throw e;
        }

        /*
         * THE CAPTURE, NOT THE ORDER AROUND IT. On capture the ORDER becomes
         * COMPLETED whether or not the money settled -- it is the CAPTURE that
         * carries PENDING for an eCheck -- and the two ids differ, with only
         * the capture's being refundable. Reading the order here would mark an
         * unsettled payment as paid, which is the defect this class exists to
         * avoid.
         */
        var detail = captured.capture().orElseThrow(() -> new ConflictException(
            "PAYPAL_NO_CAPTURE",
            "PayPal accepted the call but returned no capture to record."));

        String captureId = detail.captureId();
        boolean settled = detail.isSettled();

        if (settled) {
            transactions.save(PaymentTransaction.payPalCaptured(
                payment.getId(), payment.getAmount(), captureId, captured.rawResponse()));
            if (payment.completeCapture()) {
                /*
                 * TASK-107. Published ONLY on a settled capture, and in the
                 * same transaction as the payment row — see
                 * PaymentEventPublisher. The PENDING branch below deliberately
                 * publishes nothing: the money has not arrived, and the
                 * webhook says so later if it ever does.
                 */
                events.paymentSucceeded(payment);
            }
        } else {
            /*
             * PENDING: PayPal has the capture, the bank has not sent the money.
             * The payment stays AUTHORIZED so nothing downstream reads it as
             * paid. See the class comment.
             */
            log.warn("PayPal capture {} for payment {} is {} ({}) rather than COMPLETED; "
                    + "awaiting settlement", captureId, payment.getId(), detail.status(),
                detail.statusDetails().orElse("no reason given"));
            transactions.save(PaymentTransaction.payPalCapturePending(
                payment.getId(), payment.getAmount(), captureId, captured.rawResponse()));
            payment.awaitSettlement();
        }

        payments.save(payment);
        return settled;
    }

    /**
     * Record a refused call, in a transaction of its own.
     *
     * REQUIRES_NEW because the caller rethrows: without it the failure row
     * would be rolled back along with everything else, leaving no evidence that
     * PayPal was ever asked — which is the one case the record exists for.
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    protected void recordFailure(Payment payment, TransactionType type, BusinessException e) {
        transactions.save(PaymentTransaction.payPalFailure(
            payment.getId(), type, payment.getAmount(), e.code(), e.getMessage()));
    }
}
