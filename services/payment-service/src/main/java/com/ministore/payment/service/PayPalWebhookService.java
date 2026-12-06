package com.ministore.payment.service;

import com.ministore.common.exception.BadRequestException;
import com.ministore.payment.client.PayPalWebhookVerifier;
import com.ministore.payment.domain.Payment;
import com.ministore.payment.domain.PaymentTransaction;
import com.ministore.payment.domain.TransactionType;
import com.ministore.payment.repository.PayPalWebhookEventRepository;
import com.ministore.payment.repository.PaymentRepository;
import com.ministore.payment.repository.PaymentTransactionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;
import java.util.Optional;

/**
 * Webhooks are the authoritative word on whether money arrived — TASK-106.
 *
 * ---------------------------------------------------------------------------
 * WHY THIS OUTRANKS THE CAPTURE RESPONSE THE SHOPPER'S BROWSER TRIGGERED.
 * ---------------------------------------------------------------------------
 * TASK-106's description says to treat the webhook as "the authoritative
 * confirmation rather than the browser redirect", and TASK-105 measured the
 * case that makes it true: a bank-funded payment is an eCheck, so
 * `POST /capture` returns 201 with a capture id and a status of **PENDING**.
 * The money can still be denied days later, long after the browser has gone.
 *
 * So `PayPalPaymentService.capture` leaves such a payment AUTHORIZED, and this
 * class is what eventually moves it:
 *
 * - `PAYMENT.CAPTURE.COMPLETED` -> CAPTURED. The money is ours.
 * - `PAYMENT.CAPTURE.DENIED` / `.REVERSED` -> FAILED. It is not and will not be.
 *
 * ---------------------------------------------------------------------------
 * EXACTLY ONCE, ENFORCED BY THE DATABASE RATHER THAN BY A CHECK.
 * ---------------------------------------------------------------------------
 * PayPal retries until it receives a 2xx, so every handler sees duplicates.
 * The guard is `paypal_webhook_events`' primary key — PayPal's own event id —
 * claimed by an `ON CONFLICT DO NOTHING` that runs BEFORE the payment is
 * touched. A `findById` first would leave a window between the read and the
 * write that PayPal's own concurrent retries are quite capable of hitting.
 *
 * **Two more obvious implementations were written and both were wrong**, which
 * `PayPalWebhookEventRepository.claim` documents at length: `save()` silently
 * UPDATES, because the id is assigned rather than generated; and letting the
 * constraint throw poisons this transaction, so the commit fails with a 500 —
 * which PayPal retries, turning a routine redelivery into a loop.
 *
 * The same intent as internal-identity-service's `uq_audit_logs_source_event`
 * for Kafka, which is the project's established answer to at-least-once.
 *
 * ---------------------------------------------------------------------------
 * AN UNHANDLED TYPE IS RECORDED, NOT DISCARDED.
 * ---------------------------------------------------------------------------
 * PayPal sends many event types and this service acts on three. The rest are
 * stored with `handled = false`, so "we ignore that" and "that never arrived"
 * stay distinguishable — only one of those is a bug, and without the row they
 * look identical.
 */
@Service
public class PayPalWebhookService {

    private static final Logger log = LoggerFactory.getLogger(PayPalWebhookService.class);

    private static final String CAPTURE_COMPLETED = "PAYMENT.CAPTURE.COMPLETED";
    private static final String CAPTURE_DENIED = "PAYMENT.CAPTURE.DENIED";
    private static final String CAPTURE_REVERSED = "PAYMENT.CAPTURE.REVERSED";

    private final PayPalWebhookVerifier verifier;
    private final PayPalWebhookEventRepository events;
    private final PaymentRepository payments;
    private final PaymentTransactionRepository transactions;
    private final ObjectMapper json = new ObjectMapper();

    public PayPalWebhookService(PayPalWebhookVerifier verifier,
                                PayPalWebhookEventRepository events,
                                PaymentRepository payments,
                                PaymentTransactionRepository transactions) {
        this.verifier = verifier;
        this.events = events;
        this.payments = payments;
        this.transactions = transactions;
    }

    /** What the endpoint should answer, and why — for the log, not the caller. */
    public enum Outcome {
        /** Verified, new, and acted on. */
        APPLIED,
        /** Verified and new, but of a type nothing here handles. */
        IGNORED,
        /** Seen before. PayPal is retrying; the first delivery already did the work. */
        DUPLICATE
    }

    /**
     * Verify, record, and act — in that order, because each step guards the next.
     *
     * @throws BadRequestException when the signature does not verify. **This is
     *         the only unverified input this service accepts**, so the refusal
     *         is deliberately indistinguishable from a malformed body: an
     *         attacker probing the endpoint learns nothing about which part of
     *         their forgery was wrong.
     */
    @Transactional
    public Outcome handle(Map<String, String> headers, String rawBody) {
        if (!verifier.isGenuine(headers, rawBody)) {
            throw new BadRequestException("WEBHOOK_NOT_VERIFIED",
                "This webhook could not be verified.");
        }

        JsonNode event = parse(rawBody);
        String eventId = text(event, "id");
        String eventType = text(event, "event_type");

        if (eventId == null || eventType == null) {
            throw new BadRequestException("WEBHOOK_NOT_VERIFIED",
                "This webhook could not be verified.");
        }

        String captureId = Optional.ofNullable(event.get("resource"))
            .map(resource -> resource.get("id"))
            .filter(JsonNode::isString)
            .map(JsonNode::asString)
            .orElse(null);

        boolean handled = switch (eventType) {
            case CAPTURE_COMPLETED, CAPTURE_DENIED, CAPTURE_REVERSED -> true;
            default -> false;
        };

        /*
         * CLAIMING THE EVENT ID IS THE LOCK, and it happens before the payment
         * is touched so a concurrent redelivery loses here rather than halfway
         * through. `claim` is an ON CONFLICT DO NOTHING returning the row
         * count: 0 means someone else got there first.
         *
         * Not `save()`, and not a caught constraint violation. The repository
         * records why both of those fail; the short version is that one
         * silently UPDATES and the other poisons this transaction so the
         * commit 500s, which PayPal would retry forever.
         */
        if (events.claim(eventId, eventType, captureId, handled, rawBody) == 0) {
            log.info("PayPal redelivered webhook {} ({}); already processed",
                eventId, eventType);
            return Outcome.DUPLICATE;
        }

        if (!handled) {
            log.info("Recorded PayPal webhook {} of unhandled type {}", eventId, eventType);
            return Outcome.IGNORED;
        }

        apply(eventType, captureId, eventId);
        return Outcome.APPLIED;
    }

    /**
     * Move the payment, found by the capture id this service stored when it
     * captured.
     *
     * A webhook for a capture we have no record of is NOT an error: a refund
     * issued from PayPal's own dashboard produces one, and so does any payment
     * taken outside this service. It is logged and the event row stays as the
     * evidence.
     */
    private void apply(String eventType, String captureId, String eventId) {
        if (captureId == null) {
            log.warn("PayPal webhook {} of type {} carries no resource id", eventId, eventType);
            return;
        }

        Optional<PaymentTransaction> capture = transactions
            .findFirstByProviderReferenceAndType(captureId, TransactionType.CAPTURE);

        if (capture.isEmpty()) {
            log.warn("PayPal webhook {} concerns capture {}, which this service "
                + "did not record. Stored as evidence and not applied.", eventId, captureId);
            return;
        }

        Payment payment = payments.findById(capture.get().getPaymentId()).orElse(null);
        if (payment == null) {
            log.error("Capture {} has no payment, which should be impossible", captureId);
            return;
        }

        boolean changed = switch (eventType) {
            case CAPTURE_COMPLETED -> payment.completeCapture();
            /*
             * DENIED and REVERSED both end as FAILED, and `fail()` refuses to
             * overwrite a CAPTURED payment — a reversal after settlement is a
             * refund, which TASK-107 owns, not a retroactive failure.
             */
            case CAPTURE_DENIED, CAPTURE_REVERSED -> payment.fail();
            default -> false;
        };

        if (changed) {
            payments.save(payment);
            log.info("PayPal webhook {} moved payment {} to {}",
                eventId, payment.getId(), payment.getStatus());
        } else {
            log.info("PayPal webhook {} left payment {} at {}; nothing to change",
                eventId, payment.getId(), payment.getStatus());
        }
    }

    private JsonNode parse(String rawBody) {
        try {
            return json.readTree(rawBody);
        } catch (RuntimeException e) {
            // Same refusal as a bad signature: see handle's javadoc.
            throw new BadRequestException("WEBHOOK_NOT_VERIFIED",
                "This webhook could not be verified.");
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isString() && !value.asString().isBlank()
            ? value.asString()
            : null;
    }
}
