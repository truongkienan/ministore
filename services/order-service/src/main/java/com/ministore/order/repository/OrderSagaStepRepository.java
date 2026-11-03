package com.ministore.order.repository;

import com.ministore.order.domain.OrderSagaStep;
import com.ministore.order.domain.SagaOutcome;
import com.ministore.order.domain.SagaStep;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface OrderSagaStepRepository extends JpaRepository<OrderSagaStep, UUID> {

    /**
     * Has this event already been recorded?
     *
     * A pre-check, which is normally the read-then-write that loses under
     * concurrency — and is safe HERE only because every caller holds a
     * pessimistic lock on the order first, which serialises all of that order's
     * steps. CheckoutSaga's comment carries the reasoning.
     *
     * uq_order_saga_steps_source_event remains the real guarantee. If this check
     * is ever bypassed the index still refuses the duplicate; the check exists so
     * the common case is a clean skip rather than a constraint violation, which
     * would mark the transaction rollback-only and take the whole consume with it.
     */
    boolean existsBySourceEventId(UUID sourceEventId);

    /**
     * Has this (order, step, variant) already been recorded, whatever event
     * carried it?
     *
     * The companion to existsBySourceEventId, and NOT redundant with it. That
     * one catches a true Kafka redelivery, which carries the same eventId. This
     * one catches the same reservation arriving under a DIFFERENT event id —
     * which uq_order_saga_steps_source_event cannot see, and which a replayed or
     * re-emitted inventory event would produce.
     *
     * Without this the second one reaches
     * uq_order_saga_steps_order_step_variant as a constraint violation, marking
     * the transaction rollback-only and taking the whole consume down with it.
     * The index is the guarantee; this check is what keeps the common case from
     * being an exception.
     */
    boolean existsByOrderIdAndStepAndVariantId(UUID orderId, SagaStep step, UUID variantId);

    /**
     * Has this order already reached this step at all, whatever event carried it?
     *
     * For the ORDER-LEVEL steps, whose variant_id is null — PAYMENT_CAPTURE,
     * ORDER_CONFIRM, NOTIFY. The variant-keyed check above cannot serve them,
     * because passing a null variantId to a derived query generates
     * `variant_id is null` rather than the NULLS NOT DISTINCT comparison the
     * index uses.
     *
     * uq_order_saga_steps_order_step_variant already REFUSES the second row. The
     * point of asking first is that a refusal arrives as a
     * DataIntegrityViolationException, which marks the transaction rollback-only
     * and fails the whole consume — ten retries and then a silent drop, since no
     * dead-letter topic exists (TASK-203). A second distinct payment event for
     * one order is anomalous and worth an ERROR log, but not worth losing the
     * event over.
     */
    boolean existsByOrderIdAndStep(UUID orderId, SagaStep step);

    /**
     * How many DISTINCT variants of this order have been reserved.
     *
     * DISTINCT is not defensive. inventory-service merges duplicate lines before
     * reserving — `lines.merge(variantId, quantity, Integer::sum)` — so an order
     * listing the same variant twice produces ONE InventoryReserved. Counting
     * rows instead of distinct variants would be correct only by accident, and
     * uq_order_saga_steps_order_step_variant makes the two equal in practice;
     * saying DISTINCT means the count stays right even if that index is ever
     * relaxed.
     */
    @Query("""
        select count(distinct s.variantId) from OrderSagaStep s
        where s.orderId = :orderId
          and s.step = :step
          and s.outcome = :outcome
        """)
    long countDistinctVariants(@Param("orderId") UUID orderId,
                               @Param("step") SagaStep step,
                               @Param("outcome") SagaOutcome outcome);

    /** The order's saga, oldest first — for the dashboard and for debugging. */
    List<OrderSagaStep> findByOrderIdOrderByOccurredAtAsc(UUID orderId);
}
