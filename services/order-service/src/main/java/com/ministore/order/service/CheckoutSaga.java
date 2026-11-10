package com.ministore.order.service;

import com.ministore.order.domain.CancellationReason;
import com.ministore.order.domain.Order;
import com.ministore.order.domain.OrderSagaStep;
import com.ministore.order.domain.OrderStatus;
import com.ministore.order.domain.OutboxAggregate;
import com.ministore.common.outbox.OutboxEvent;
import com.ministore.order.domain.SagaOutcome;
import com.ministore.order.domain.SagaStep;
import com.ministore.order.event.InventoryEventEnvelope;
import com.ministore.order.event.OrderConfirmedPayload;
import com.ministore.order.event.PaymentEventEnvelope;
import com.ministore.order.repository.OrderRepository;
import com.ministore.order.repository.OrderSagaStepRepository;
import com.ministore.common.outbox.OutboxEventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The checkout saga, orchestrated inside order-service — TASK-097.
 *
 * ORCHESTRATION rather than choreography, which is the recommendation the task
 * asked to be justified. The order owns the outcome: it is the record the
 * customer sees, the thing that must end up CONFIRMED or CANCELLED and never
 * half of each. Choreography would scatter that decision across inventory and
 * payment, each knowing a fragment of the rule and none able to answer "what
 * happened to this order" — and the compensation at step 5 would have no single
 * place to live.
 *
 * THE FOUR CONSUMERS, completed by TASK-099: InventoryReserved and
 * InventoryReservationFailed from inventory-service, PaymentSucceeded and
 * PaymentFailed from payment-service. PENDING → PAID → CONFIRMED is reachable
 * as of TASK-099; TASK-097 could only reach the COD half, and Change Log v9.9
 * had already overturned the expected result's CONFIRMED-then-PAID ordering in
 * favour of PAID → CONFIRMED.
 *
 * WHAT IS STILL NOT REAL, stated plainly: nothing PRODUCES payment events.
 * payment-service arrives in Phase 10, so PaymentEventListener is off by
 * default and the payment logic here is built against kafka-events.md's
 * documented payload rather than an observed message. No stub producer was
 * added — a fake PaymentSucceeded would make a test pass while proving nothing,
 * and Phase 10 would delete it.
 *
 * THE CONCURRENCY MODEL is the part worth reading twice, and TASK-099 widened
 * it. inventory-service reserves an order all-or-nothing but emits one
 * InventoryReserved PER VARIANT, keyed by variantId so per-variant ordering
 * holds on inventory-events — so a three-line order arrives as three events on
 * up to three partitions, consumed concurrently in any order. A single event
 * therefore does NOT mean the order's stock is held.
 *
 * On top of that, a PAYPAL order needs stock AND payment, which arrive from two
 * different services on two different topics in either order. So no consumer
 * knows whether it is the last to arrive: each records its own step and then
 * asks confirmIfReady, and whichever runs second confirms. Every method here
 * takes a pessimistic lock on the order first, which serialises all decisions
 * about one order while leaving different orders concurrent.
 */
@Service
public class CheckoutSaga {

    private static final Logger log = LoggerFactory.getLogger(CheckoutSaga.class);

    public static final String ORDER_CONFIRMED = "OrderConfirmed";

    private final OrderRepository orders;
    private final OrderSagaStepRepository steps;
    private final OutboxEventRepository outbox;
    private final OrderStatusService statuses;
    private final OrderCancelledPublisher cancellations;
    private final ObjectMapper objectMapper;

    public CheckoutSaga(OrderRepository orders,
                        OrderSagaStepRepository steps,
                        OutboxEventRepository outbox,
                        OrderStatusService statuses,
                        OrderCancelledPublisher cancellations,
                        ObjectMapper objectMapper) {
        this.orders = orders;
        this.steps = steps;
        this.outbox = outbox;
        this.statuses = statuses;
        this.cancellations = cancellations;
        this.objectMapper = objectMapper;
    }

    /**
     * One variant's stock is held. Advances the order only if that was the LAST
     * outstanding line.
     *
     * @return true if this delivery was recorded, false if it was a redelivery
     *         already on file
     */
    @Transactional
    public boolean onStockReserved(InventoryEventEnvelope envelope) {
        var payload = envelope.payload();
        UUID orderId = payload.orderId();

        // LOCK FIRST, before the duplicate check and before counting. Taking the
        // lock after either would reopen the race it exists to close.
        Optional<Order> maybe = orders.lockById(orderId);
        if (maybe.isEmpty()) {
            // An inventory event for an order this service does not have. Not
            // retryable — redelivering cannot make the order appear — so it is
            // recorded as a warning and consumed.
            log.warn("InventoryReserved for unknown order {}; ignoring", orderId);
            return true;
        }
        Order order = maybe.get();

        if (alreadyRecorded(envelope)) {
            log.debug("Inventory event {} already recorded for order {}; ignoring the redelivery",
                envelope.eventId(), order.getOrderNumber());
            return false;
        }

        Map<String, Object> detail = new HashMap<>();
        detail.put("warehouseId", asString(payload.warehouseId()));
        detail.put("quantity", payload.quantity());

        steps.save(new OrderSagaStep(orderId, SagaStep.STOCK_RESERVE, SagaOutcome.SUCCEEDED,
            payload.variantId(), envelope.eventId(), detail, envelope.occurredAt()));

        // flush() so the count in confirmIfReady sees the row just written.
        // Without it Hibernate may still be holding the insert, and the order
        // would be one line short of complete on its own final event — hanging
        // forever.
        steps.flush();

        confirmIfReady(order);
        return true;
    }

    /**
     * Reservation failed, so the order is cancelled.
     *
     * Step 3's compensation is "none — the reservation never happened", and that
     * is literally true here: StockMovementExecutor validates every line in a
     * first pass and emits the failure BEFORE touching any stock, so there is
     * never a partial hold to release. Exactly one InventoryReservationFailed
     * arrives and no InventoryReserved does.
     */
    @Transactional
    public boolean onStockReservationFailed(InventoryEventEnvelope envelope) {
        var payload = envelope.payload();
        UUID orderId = payload.orderId();

        Optional<Order> maybe = orders.lockById(orderId);
        if (maybe.isEmpty()) {
            log.warn("InventoryReservationFailed for unknown order {}; ignoring", orderId);
            return true;
        }
        Order order = maybe.get();

        if (alreadyRecorded(envelope)) {
            log.debug("Inventory event {} already recorded for order {}; ignoring the redelivery",
                envelope.eventId(), order.getOrderNumber());
            return false;
        }

        Map<String, Object> detail = new HashMap<>();
        detail.put("requested", payload.requested());
        detail.put("available", payload.available());
        detail.put("reason", payload.reason());

        steps.save(new OrderSagaStep(orderId, SagaStep.STOCK_RESERVE, SagaOutcome.FAILED,
            payload.variantId(), envelope.eventId(), detail, envelope.occurredAt()));

        // The reason is CUSTOMER-FACING — TASK-095 publishes it verbatim on the
        // tracking timeline, and this is the only explanation a customer gets for
        // an order that vanished. So it says what happened in their terms and
        // carries no variant id, no warehouse, and no stock figure: those are
        // facts about our operation, they are on the step row, and
        // "variant 7c2a… had 1 of 3" means nothing to the person who ordered.
        // The internal note carries the detail.
        statuses.transition(orderId, OrderStatus.CANCELLED,
            "Some items are no longer available, so this order could not be completed.",
            "Reservation failed: variant %s wanted %s had %s (%s)".formatted(
                payload.variantId(), payload.requested(), payload.available(), payload.reason()),
            "SYSTEM");

        // Same transaction as the status change, so the two cannot disagree —
        // MANDATORY on the publisher enforces it.
        //
        // Nothing is held on this path: StockMovementExecutor validates every
        // line in a first pass and emits the failure before touching stock, so
        // inventory's release will find no open holds and log that it found
        // none. The event is published anyway, because "a cancelled order always
        // emits exactly one OrderCancelled" is a simpler rule than one with an
        // exception in it, and payment-service needs it in Phase 10.
        cancellations.cancelled(order, CancellationReason.INSUFFICIENT_STOCK, "SYSTEM");

        log.info("Order {} cancelled — reservation failed ({})",
            order.getOrderNumber(), payload.reason());

        return true;
    }

    // ===================================================================
    //  Payment — TASK-099, steps 4 and 5
    // ===================================================================

    /**
     * Money settled. Moves the order to PAID, then confirms it if the stock is
     * also held — TASK-099.
     *
     * TWO TRANSITIONS FROM ONE EVENT, which is what
     * docs/distributed-transactions.md's sequence asks for: "status PAID, then
     * CONFIRMED". The alternative is an order sitting at PAID with nothing
     * scheduled to move it, since no further event is coming.
     *
     * Each transition writes its own history row, so a customer's tracking
     * timeline shows both — which is correct, they are two real things that
     * happened.
     *
     * A COD order should never receive one of these, but if it does the
     * transition is still legal (PENDING → PAID) and confirmIfReady treats it as
     * having nothing to capture. Recorded rather than guarded: refusing would
     * mean deciding that payment-service is wrong about its own payment.
     */
    @Transactional
    public boolean onPaymentSucceeded(PaymentEventEnvelope envelope) {
        var payload = envelope.payload();
        UUID orderId = payload.orderId();

        Optional<Order> maybe = orders.lockById(orderId);
        if (maybe.isEmpty()) {
            log.warn("PaymentSucceeded for unknown order {}; ignoring", orderId);
            return true;
        }
        Order order = maybe.get();

        if (alreadyCaptured(envelope, order)) {
            return false;
        }

        Map<String, Object> detail = new HashMap<>();
        detail.put("paymentId", asString(payload.paymentId()));
        detail.put("amount", payload.amount());
        detail.put("currency", payload.currency());
        detail.put("providerReference", payload.providerReference());

        steps.save(new OrderSagaStep(orderId, SagaStep.PAYMENT_CAPTURE, SagaOutcome.SUCCEEDED,
            null, envelope.eventId(), detail, envelope.occurredAt()));
        steps.flush();

        // PENDING → PAID. A no-op if already PAID, which OrderTransition.isNoOp
        // handles without writing a second history row.
        statuses.transition(orderId, OrderStatus.PAID,
            "Payment received.", null, "SYSTEM");

        // The same managed instance transition just mutated, so this sees PAID
        // and confirmIfReady's payment precondition is satisfied.
        confirmIfReady(order);
        return true;
    }

    /**
     * Payment failed, so the order is cancelled and the stock released —
     * TASK-099, and STEP 5, which docs/distributed-transactions.md calls "the
     * one that matters. It is the only point where a real compensation runs, and
     * it is the reason this flow is orchestrated."
     *
     * Unlike the reservation-failure path, stock IS held here: the order reached
     * payment, which means inventory confirmed the hold first. So the
     * OrderCancelled this publishes does real work — inventory-service releases
     * the reservation on consuming it, which the TASK-097 live run already
     * demonstrated end to end.
     *
     * What is NOT here is a refund, and there is nothing to refund: a FAILED
     * payment captured no money. The refund case is a cancellation AFTER a
     * successful capture, which is TASK-098's PAID path and needs
     * payment-service.
     */
    @Transactional
    public boolean onPaymentFailed(PaymentEventEnvelope envelope) {
        var payload = envelope.payload();
        UUID orderId = payload.orderId();

        Optional<Order> maybe = orders.lockById(orderId);
        if (maybe.isEmpty()) {
            log.warn("PaymentFailed for unknown order {}; ignoring", orderId);
            return true;
        }
        Order order = maybe.get();

        if (alreadyCaptured(envelope, order)) {
            return false;
        }

        Map<String, Object> detail = new HashMap<>();
        detail.put("paymentId", asString(payload.paymentId()));
        detail.put("errorCode", payload.errorCode());
        detail.put("errorMessage", payload.errorMessage());

        steps.save(new OrderSagaStep(orderId, SagaStep.PAYMENT_CAPTURE, SagaOutcome.FAILED,
            null, envelope.eventId(), detail, envelope.occurredAt()));

        // The reason is CUSTOMER-FACING, so it carries no provider error code.
        // "INSTRUMENT_DECLINED" is true, unhelpful, and not the customer's
        // vocabulary; the internal note carries it for support.
        statuses.transition(orderId, OrderStatus.CANCELLED,
            "We could not take payment for this order, so it has been cancelled.",
            "Payment failed: %s (%s)".formatted(payload.errorCode(), payload.errorMessage()),
            "SYSTEM");

        cancellations.cancelled(order, CancellationReason.PAYMENT_FAILED, "SYSTEM");

        log.info("Order {} cancelled — payment failed ({})",
            order.getOrderNumber(), payload.errorCode());

        return true;
    }

    /**
     * Confirms the order if EVERY precondition now holds, and does nothing
     * otherwise — TASK-099.
     *
     * CALLED FROM BOTH CONSUMERS, which is what makes this a saga rather than a
     * sequence. A PAYPAL order needs two independent things: all its lines
     * reserved, and its payment captured. Those arrive as events from two
     * different services on two different topics, in EITHER ORDER, and neither
     * consumer can know whether it is the last to arrive. So both record their
     * own step and then ask this one question, and whichever runs second
     * confirms. The order of arrival stops mattering.
     *
     * Earlier this method was confirmIfNothingToCapture and only the inventory
     * consumer called it, because TASK-097 had no payment events to wait for.
     *
     * THE TWO PRECONDITIONS:
     *
     *   Stock — all distinct variants reserved. DISTINCT because
     *   inventory-service merges duplicate lines before reserving, so an order
     *   listing one variant twice gets a single event.
     *
     *   Payment — for an online-capture method only, and the test is simply
     *   `status == PAID`. No second query: PAID *is* the record that money
     *   settled, written by onPaymentSucceeded, so asking the status is asking
     *   about the payment. A COD order has nothing to capture and skips this.
     *
     * Confirmable statuses are PENDING (the COD path) and PAID (the online
     * path). Anything else means the order has already moved on — CONFIRMED
     * already, or CANCELLED — and re-running the confirm block would violate
     * uq_order_saga_steps_order_step_variant on ORDER_CONFIRM's null variant,
     * thanks to NULLS NOT DISTINCT.
     *
     * Branching on order-service's OWN PaymentMethod enum, not on
     * payment_methods.requires_online_capture, which
     * docs/distributed-transactions.md names as the thing to read. That column
     * lives in payment-service's schema, and reading it would mean querying
     * another service's database — forbidden, and the reason the doc gives for
     * the column ("rather than the flow branching on a hard-coded string")
     * cannot be honoured from here at all.
     */
    private void confirmIfReady(Order order) {
        OrderStatus status = order.getStatus();

        if (status != OrderStatus.PENDING && status != OrderStatus.PAID) {
            log.info("Order {} is already {}; not confirming again",
                order.getOrderNumber(), status);
            return;
        }

        long reserved = steps.countDistinctVariants(
            order.getId(), SagaStep.STOCK_RESERVE, SagaOutcome.SUCCEEDED);
        long expected = orders.countDistinctVariants(order.getId());

        if (reserved < expected) {
            log.info("Order {} has {} of {} line(s) reserved; waiting",
                order.getOrderNumber(), reserved, expected);
            return;
        }

        if (order.getPaymentMethod().requiresOnlineCapture() && status != OrderStatus.PAID) {
            log.info("Order {} is {} with all {} line(s) reserved — awaiting payment",
                order.getOrderNumber(), order.getPaymentMethod(), expected);
            return;
        }

        // THE MIRROR OF THE CHECK ABOVE, and it exists because TASK-103 made
        // DELIVERED → PAID legal.
        //
        // Confirm from PAID only when the method requires online capture;
        // confirm from PENDING only when it does not. A COD order reaches
        // CONFIRMED from PENDING with nothing captured, then runs to DELIVERED,
        // and only then settles — so a COD order that is PAID has already been
        // delivered, and confirming it would walk it BACKWARDS from PAID to
        // CONFIRMED and write a history row saying so.
        //
        // The status guard above cannot catch this: it asks what the order is
        // now, and "PAID" is legitimate for both a prepaid order awaiting
        // confirmation and a COD order that has already been handed over. The
        // payment method is what distinguishes them.
        if (!order.getPaymentMethod().requiresOnlineCapture() && status == OrderStatus.PAID) {
            log.info("Order {} is a settled {} order; it was confirmed before delivery "
                    + "and will not be confirmed again",
                order.getOrderNumber(), order.getPaymentMethod());
            return;
        }

        log.info("Order {} is ready to confirm: {} line(s) reserved, {}",
            order.getOrderNumber(), expected,
            order.getPaymentMethod().requiresOnlineCapture() ? "payment captured"
                : "nothing to capture");

        statuses.transition(order.getId(), OrderStatus.CONFIRMED,
            "Your order is confirmed and we are preparing it.",
            null, "SYSTEM");

        steps.save(new OrderSagaStep(order.getId(), SagaStep.ORDER_CONFIRM,
            SagaOutcome.SUCCEEDED, null, null, null, null));

        // The lines are fetched HERE and nowhere else on this path.
        //
        // lockById deliberately does not fetch them — PostgreSQL refuses FOR
        // UPDATE on the nullable side of an outer join — so the explicit read
        // happens at the one point that needs them. A PAYPAL order returns above
        // and never pays for this query at all.
        //
        // Same transaction and same persistence context as the lock, so this is
        // a cheap second read of an order already in memory, and the JOIN FETCH
        // means OrderConfirmedPayload is built from an initialised collection
        // rather than relying on lazy loading still being available.
        Order withItems = orders.findByIdWithItems(order.getId()).orElseThrow();

        // The status change and this outbox row commit together, which is what
        // makes step 6's "retried; the outbox row and status change commit
        // together" true by construction rather than by care.
        outbox.save(new OutboxEvent(
            OutboxAggregate.ORDER.name(),
            order.getId(),
            ORDER_CONFIRMED,
            objectMapper.writeValueAsString(OrderConfirmedPayload.of(withItems))));

        log.info("Order {} CONFIRMED and {} queued", order.getOrderNumber(), ORDER_CONFIRMED);
    }

    /**
     * A pre-check, which is normally the read-then-write that loses under
     * concurrency — and is safe here ONLY because the caller already holds the
     * order's pessimistic lock, so no second transaction can be between this
     * check and the insert for the same order.
     *
     * The unique index on source_event_id is still the real guarantee. This
     * check exists so a redelivery is a clean skip rather than a constraint
     * violation, because a violation marks the transaction rollback-only and
     * would take the whole consume down with it — the defect TASK-092 and
     * TASK-096 both hit.
     */
    private boolean alreadyRecorded(InventoryEventEnvelope envelope) {
        if (envelope.eventId() != null && steps.existsBySourceEventId(envelope.eventId())) {
            return true;
        }

        // TWO checks, because they catch different things. The one above catches
        // a true Kafka redelivery, which carries the same eventId. This one
        // catches the same reservation arriving under a DIFFERENT event id, from
        // a replay or a re-emit — invisible to the source_event_id index, and
        // otherwise a constraint violation on
        // uq_order_saga_steps_order_step_variant that would poison the
        // transaction rather than being the harmless duplicate it is.
        UUID variantId = envelope.payload().variantId();
        return variantId != null && steps.existsByOrderIdAndStepAndVariantId(
            envelope.payload().orderId(), SagaStep.STOCK_RESERVE, variantId);
    }

    /**
     * Has a payment outcome already been recorded for this order?
     *
     * TWO CHECKS, mirroring the inventory path, and the second one matters more
     * here than it looks.
     *
     * The first catches a true Kafka redelivery, same event id. The second
     * catches a DIFFERENT payment event for an order that already has a
     * PAYMENT_CAPTURE row — which uq_order_saga_steps_order_step_variant always
     * refused, PAYMENT_CAPTURE's variant_id being null and NULLS NOT DISTINCT
     * making it unique per order. The refusal arrives as a
     * DataIntegrityViolationException that marks the transaction rollback-only
     * and fails the whole consume: ten retries and then a silent drop, because
     * no dead-letter topic exists yet (TASK-203). So the check turns a thrown
     * failure into an ERROR log that is actually visible.
     *
     * A second distinct payment outcome for one order SHOULD NOT HAPPEN —
     * payment-service's `payments` table has UNIQUE (order_id) — so it is logged
     * at ERROR rather than debug. Anomalous, recorded, and survivable.
     *
     * NOTE THIS EXCEEDS THE SPEC. kafka-events.md's idempotency table gives
     * order-service's protection against PaymentSucceeded as "status transitions
     * are guarded; PAID → PAID is a no-op". That stops a double transition but
     * not a duplicate step row, and it cannot tell a redelivery from a second
     * genuine payment. These checks can.
     */
    private boolean alreadyCaptured(PaymentEventEnvelope envelope, Order order) {
        if (envelope.eventId() != null && steps.existsBySourceEventId(envelope.eventId())) {
            log.debug("Payment event {} already recorded for order {}; ignoring the redelivery",
                envelope.eventId(), order.getOrderNumber());
            return true;
        }

        if (steps.existsByOrderIdAndStep(order.getId(), SagaStep.PAYMENT_CAPTURE)) {
            log.error("Order {} already has a payment outcome recorded; "
                    + "ignoring a SECOND distinct {} (event {}). "
                    + "payment-service has UNIQUE (order_id) on payments, so this "
                    + "should not happen and is worth investigating.",
                order.getOrderNumber(), envelope.eventType(), envelope.eventId());
            return true;
        }

        return false;
    }

    /** Maps hold JSON-friendly values; a UUID would serialise unpredictably. */
    private static String asString(UUID value) {
        return value == null ? null : value.toString();
    }
}
