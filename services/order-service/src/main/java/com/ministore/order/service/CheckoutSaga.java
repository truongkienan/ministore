package com.ministore.order.service;

import com.ministore.order.domain.CancellationReason;
import com.ministore.order.domain.Order;
import com.ministore.order.domain.OrderSagaStep;
import com.ministore.order.domain.OrderStatus;
import com.ministore.order.domain.OutboxAggregate;
import com.ministore.order.domain.OutboxEvent;
import com.ministore.order.domain.SagaOutcome;
import com.ministore.order.domain.SagaStep;
import com.ministore.order.event.InventoryEventEnvelope;
import com.ministore.order.event.OrderConfirmedPayload;
import com.ministore.order.repository.OrderRepository;
import com.ministore.order.repository.OrderSagaStepRepository;
import com.ministore.order.repository.OutboxEventRepository;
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
 * WHAT THIS DOES NOT DO, stated plainly: it cannot reach PAID. payment-service
 * does not exist until Phase 10 and nothing produces PaymentSucceeded, so the
 * PAYPAL path stops at "stock reserved, awaiting payment" by design rather than
 * by defect. No stub producer was added — a fake PaymentSucceeded would make a
 * test pass while proving nothing, and Phase 10 would delete it. TASK-097's
 * expected result names "PENDING to CONFIRMED to PAID"; the reachable half is
 * COD, and Change Log v9.9 had already overturned that ordering in favour of
 * PAID → CONFIRMED anyway.
 *
 * THE CONCURRENCY MODEL is the part worth reading twice. inventory-service
 * reserves an order all-or-nothing but emits one InventoryReserved PER VARIANT,
 * keyed by variantId so per-variant ordering holds on inventory-events — so a
 * three-line order arrives as three events on up to three partitions, consumed
 * concurrently in any order. A single event therefore does NOT mean the order's
 * stock is held. Every method here takes a pessimistic lock on the order first,
 * which serialises all decisions about one order while leaving different orders
 * concurrent.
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

        // flush() so the count below sees the row just written. Without it
        // Hibernate may still be holding the insert, and the order would be one
        // line short of complete on its own final event — hanging forever.
        steps.flush();

        long reserved = steps.countDistinctVariants(
            orderId, SagaStep.STOCK_RESERVE, SagaOutcome.SUCCEEDED);
        long expected = orders.countDistinctVariants(orderId);

        if (reserved < expected) {
            log.info("Order {} has {} of {} line(s) reserved; waiting",
                order.getOrderNumber(), reserved, expected);
            return true;
        }

        log.info("Order {} has all {} line(s) reserved", order.getOrderNumber(), expected);
        confirmIfNothingToCapture(order);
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

    /**
     * Confirms the order if there is nothing to capture online, and does nothing
     * if there is.
     *
     * THE COD DIVERGENCE, and the decision Change Log v9.9 has to be narrowed
     * for. That entry recorded "InventoryReserved advances no status at all",
     * which is right for PAYPAL and wrong in general: COD has no online capture,
     * so no PaymentSucceeded ever arrives, and taken literally a COD order would
     * sit at PENDING until the reservation timeout released its stock. COD is the
     * default payment method in this system.
     *
     * So reservation confirms a COD order and leaves a PAYPAL one PENDING.
     * OrderTransition already permits both edges and labels PENDING → CONFIRMED
     * "the COD path", so nothing about the state machine changes.
     *
     * Branching on order-service's OWN PaymentMethod enum, not on
     * payment_methods.requires_online_capture, which
     * docs/distributed-transactions.md names as the thing to read. That column
     * lives in payment-service's schema, and reading it would mean querying
     * another service's database — forbidden, and the reason the doc gives for
     * the column ("rather than the flow branching on a hard-coded string") cannot
     * be honoured from here at all.
     */
    private void confirmIfNothingToCapture(Order order) {
        // Already moved on, so there is nothing to confirm.
        //
        // Reachable when a genuinely new variant event arrives for an order that
        // is no longer PENDING — a data inconsistency rather than a normal flow,
        // but one that would otherwise re-run the whole confirm block. The
        // transition itself is a no-op by OrderTransition.isNoOp, so the status
        // is safe; the ORDER_CONFIRM step row is not, and would violate
        // uq_order_saga_steps_order_step_variant on its null variant thanks to
        // NULLS NOT DISTINCT.
        if (order.getStatus() != OrderStatus.PENDING) {
            log.info("Order {} is already {}; not confirming again",
                order.getOrderNumber(), order.getStatus());
            return;
        }

        if (order.getPaymentMethod().requiresOnlineCapture()) {
            log.info("Order {} is {} — stock held, awaiting payment",
                order.getOrderNumber(), order.getPaymentMethod());
            return;
        }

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

    /** Maps hold JSON-friendly values; a UUID would serialise unpredictably. */
    private static String asString(UUID value) {
        return value == null ? null : value.toString();
    }
}
