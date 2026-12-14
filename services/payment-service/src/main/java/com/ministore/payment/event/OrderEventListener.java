package com.ministore.payment.event;

import com.ministore.payment.config.KafkaConfig;
import com.ministore.payment.domain.Payment;
import com.ministore.payment.domain.PaymentTransaction;
import com.ministore.payment.repository.PaymentRepository;
import com.ministore.payment.repository.PaymentTransactionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.util.Optional;

/**
 * Cash on Delivery, driven entirely by `order-events` — TASK-103.
 *
 * Two events, and nothing else touches a payment:
 *
 *   OrderCreated with COD or PAYPAL → a PENDING payment row
 *   OrderDelivered                 → CAPTURED + PaymentSucceeded
 *
 * THE MONEY BOUNDARY STAYS ONE-DIRECTIONAL. This service never writes an order
 * status — kafka-events.md is explicit about it. It captures and publishes;
 * order-service consumes PaymentSucceeded and decides that means PAID. That is
 * why TASK-103 needed no API on this service at all.
 *
 * WHY A CONSUMER RATHER THAN AN ENDPOINT: a dashboard endpoint would need the
 * JwtDecoder TASK-101 deliberately deferred, plus a decision about which of the
 * two account domains authorises collecting cash. The delivery is already
 * recorded by order-service's own status transition, and that transition already
 * publishes. Consuming it adds no new source of truth.
 *
 * IDEMPOTENCY IS THE WHOLE DESIGN HERE, because Kafka delivers at least once
 * and a double capture is the worst outcome this service can produce. WHICH
 * LAYER ACTUALLY CARRIES IT WAS ESTABLISHED BY BREAKING EACH ONE, not by
 * reasoning about them:
 *
 *   1. existsByOrderId and captureInFull are the in-process guards. Removing
 *      either makes a redelivery hit the database instead, so these make a
 *      redelivery CHEAP and QUIET rather than safe.
 *   2. uq_payments_order is the real defence. With the guard above disabled, a
 *      redelivered OrderCreated fails with "duplicate key value violates unique
 *      constraint uq_payments_order" — which is what safety looks like when two
 *      consumers race past an in-process check.
 *   3. uq_payments_idempotency_key is NOT independently load-bearing for COD,
 *      and claiming otherwise would be a comment that outlives its truth. The
 *      key is derived from the order id, so it collides in exactly the cases
 *      uq_payments_order already covers. Verified by re-deriving it from the
 *      eventId — which should in principle let a second event through — and
 *      nothing changed, because the order guard catches it first. The column is
 *      NOT NULL UNIQUE and needs a stable value; the order id is the only
 *      stable thing COD has, since no client generates a key for cash. It
 *      becomes load-bearing in TASK-105, where a PayPal client does.
 *
 * NOT CAUGHT, as of TASK-203: a parse failure propagates, and the shared
 * DefaultErrorHandler in common classifies JacksonException as non-retryable
 * and parks the record in order-events.dlt with its original bytes.
 */
@Component
public class OrderEventListener {

    private static final Logger log = LoggerFactory.getLogger(OrderEventListener.class);

    /** The method code whose payment is collected at the door. */
    private static final String COD = "COD";

    /*
     * PAYPAL ORDERS GET A PENDING ROW TOO, AND NOT DOING SO MADE THE WHOLE PAYPAL
     * PATH UNREACHABLE - TASK-184, found by running E2E-02 end to end for the
     * first time.
     *
     * This branch used to skip PAYPAL entirely, logging "payment-service records
     * nothing until TASK-105" on the reasoning that TASK-105 would create the
     * row itself, because "a PayPal payment needs a provider reference this
     * service cannot invent", and that recording a PENDING row now "would leave
     * uq_payments_order already taken when TASK-105 arrives".
     *
     * TASK-105 shipped, and it does not insert anything. `createApproval` READS
     * an existing payment - it needs the order number, amount and currency from
     * it - and then updates it with the provider reference. So did `capture`, and
     * so did `requireOwnership` in PayPalController, which answers 404 when no
     * payment row exists.
     *
     * The result was a circle with nothing in it: **the endpoint that was
     * supposed to create the payment row refused to run without one.** A real
     * PayPal order answered 404 RESOURCE_NOT_FOUND "Payment for order ..." and
     * could never be paid.
     *
     * It survived because nothing had ever driven a PayPal payment through a
     * REAL order. infra/paypal/sandbox-e2e.sh calls PayPal directly and says so
     * in its own comments; every test in this service seeds the payment row it
     * then operates on, which satisfies both sides of the circle at once. That
     * is v11.84's lesson in a new place - what is never exercised is what breaks.
     *
     * The old comment's fear is simply not reachable: uq_payments_order is taken
     * exactly once, here, and createApproval wants it to be.
     */
    private static final String PAYPAL = "PAYPAL";

    static final String ORDER_CREATED = "OrderCreated";
    static final String ORDER_DELIVERED = "OrderDelivered";

    /** `PaymentSucceeded`, per kafka-events.md. */
    static final String PAYMENT_SUCCEEDED = "PaymentSucceeded";

    /** What outbox_events.aggregate_type holds for every row this service writes. */
    private static final String AGGREGATE = "PAYMENT";

    private final PaymentRepository payments;
    private final PaymentTransactionRepository transactions;
    private final PaymentEventPublisher events;
    private final ObjectMapper objectMapper;

    public OrderEventListener(PaymentRepository payments,
                              PaymentTransactionRepository transactions,
                              PaymentEventPublisher events,
                              ObjectMapper objectMapper) {
        this.payments = payments;
        this.transactions = transactions;
        this.events = events;
        this.objectMapper = objectMapper;
    }

    @KafkaListener(topics = KafkaConfig.ORDER_EVENTS, groupId = KafkaConfig.ORDER_EVENTS_GROUP)
    @Transactional
    public void onOrderEvent(String message) {
        OrderEventEnvelope envelope = objectMapper.readValue(message, OrderEventEnvelope.class);

        switch (envelope.eventType()) {
            case ORDER_CREATED -> recordPendingPayment(envelope);
            case ORDER_DELIVERED -> captureOnDelivery(envelope);
            default -> log.debug("Ignoring {} on {}",
                envelope.eventType(), KafkaConfig.ORDER_EVENTS);
        }
    }

    /**
     * A COD order acquires its payment row at order time, PENDING.
     *
     * PayPal orders are skipped entirely: TASK-105 creates their payment when
     * the provider order is created, because a PayPal payment needs a provider
     * reference this service cannot invent. Recording a PENDING row for them
     * now would leave uq_payments_order already taken when TASK-105 arrives.
     */
    private void recordPendingPayment(OrderEventEnvelope envelope) {
        var payload = envelope.payload();

        if (!COD.equals(payload.paymentMethod()) && !PAYPAL.equals(payload.paymentMethod())) {
            log.debug("Order {} is {}, which payment-service does not handle",
                payload.orderNumber(), payload.paymentMethod());
            return;
        }

        if (payments.existsByOrderId(payload.orderId())) {
            // A redelivery. uq_payments_order would refuse the insert anyway;
            // returning here keeps the transaction clean rather than letting it
            // fail and roll back — a failed insert marks the whole transaction
            // for rollback in PostgreSQL, which would take the offset commit
            // with it and redeliver forever.
            log.info("Order {} already has a payment; ignoring redelivered {}",
                payload.orderNumber(), ORDER_CREATED);
            return;
        }

        Payment payment = payments.save(new Payment(
            payload.orderId(),
            payload.orderNumber(),
            payload.customerId(),
            payload.paymentMethod(),
            payload.currency(),
            new BigDecimal(payload.totalAmount()),
            idempotencyKeyFor(envelope)));

        log.info("Recorded PENDING {} payment {} for order {} ({} {})",
            payload.paymentMethod(), payment.getId(), payload.orderNumber(),
            payload.totalAmount(), payload.currency());
    }

    /**
     * Cash collected. The capture, the ledger row and the outbox row all commit
     * together — which is the entire reason the outbox pattern is here rather
     * than a direct KafkaTemplate.send.
     *
     * If the send were direct, a crash between capturing and publishing would
     * leave a captured payment that order-service never hears about: an order
     * stuck at DELIVERED with its money taken. The outbox makes that
     * unreachable.
     */
    private void captureOnDelivery(OrderEventEnvelope envelope) {
        var payload = envelope.payload();

        Optional<Payment> maybe = payments.findByOrderId(payload.orderId());
        if (maybe.isEmpty()) {
            // A PayPal order, or one placed before this service existed. Not an
            // error: most orders are not COD, and OrderDelivered is published
            // for all of them.
            log.debug("No payment for delivered order {}; nothing to capture",
                payload.orderNumber());
            return;
        }

        Payment payment = maybe.get();

        if (!COD.equals(payment.getMethodCode())) {
            log.debug("Payment for order {} is {}; delivery does not capture it",
                payload.orderNumber(), payment.getMethodCode());
            return;
        }

        if (!payment.captureInFull()) {
            log.info("Payment {} for order {} is already CAPTURED; ignoring redelivered {}",
                payment.getId(), payload.orderNumber(), ORDER_DELIVERED);
            return;
        }

        transactions.save(PaymentTransaction.codCapture(payment.getId(), payment.getAmount()));

        /*
         * TASK-107 moved this to the shared publisher. It was built inline
         * here, which was fine while COD was the only producer and a guarantee
         * of drift the moment PayPal's two paths joined it.
         */
        events.paymentSucceeded(payment);

        log.info("Captured {} {} on delivery of order {}; {} queued",
            payment.getCapturedAmount().toPlainString(), payment.getCurrency(),
            payload.orderNumber(), PAYMENT_SUCCEEDED);
    }

    /**
     * Derived from the ORDER id, not generated.
     *
     * A client generates this key for an online payment, as database-design.md
     * describes — but COD has no client in the loop, so the key has to come from
     * something stable about the order. The order id is exactly that, and it
     * means a redelivered OrderCreated computes the same key and hits
     * uq_payments_idempotency_key rather than creating a second payment.
     *
     * Deliberately NOT the eventId: a redelivery of the same outbox row reuses
     * its id, but TASK-097 found that the same order can legitimately arrive
     * under a DIFFERENT eventId, and keying on that would let the second one
     * through.
     */
    private static String idempotencyKeyFor(OrderEventEnvelope envelope) {
        return "cod-" + envelope.payload().orderId();
    }
}
