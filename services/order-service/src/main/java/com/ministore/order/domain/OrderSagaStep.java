package com.ministore.order.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UuidGenerator;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * One step of the checkout saga, append-only — TASK-097.
 *
 * A plain orderId rather than a @ManyToOne to Order, for the same two reasons
 * OrderStatusHistory holds one: an append-only log should not be reachable as a
 * mutable collection hanging off the aggregate, which is how "append-only"
 * quietly becomes "mostly append-only"; and the completion count reads by order
 * id without loading the order, so an association would add a join nothing
 * wants.
 *
 * No setters at all. Every field arrives through the constructor, because a step
 * record that can be edited is not a record of what happened.
 */
@Entity
@Table(name = "order_saga_steps")
public class OrderSagaStep {

    @Id
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @Column(name = "order_id", nullable = false, updatable = false)
    private UUID orderId;

    @Enumerated(EnumType.STRING)
    @Column(name = "step", nullable = false, updatable = false, length = 40)
    private SagaStep step;

    @Enumerated(EnumType.STRING)
    @Column(name = "outcome", nullable = false, updatable = false, length = 20)
    private SagaOutcome outcome;

    /**
     * Set for STOCK_RESERVE, null for order-level steps.
     *
     * inventory-service emits one InventoryReserved PER VARIANT, so this is what
     * makes completion detectable — see CheckoutSaga, which counts distinct
     * values of this column against the order's distinct variant count.
     */
    @Column(name = "variant_id", updatable = false)
    private UUID variantId;

    /**
     * The eventId of the event that caused this step, or null for a step this
     * service took on its own initiative.
     *
     * Backed by a UNIQUE-but-NULLABLE index, so the INSERT is the deduplication.
     */
    @Column(name = "source_event_id", updatable = false)
    private UUID sourceEventId;

    /**
     * The salient facts — quantity and warehouse for a reservation, the
     * requested/available/reason triple for a failure.
     *
     * A Map, never a pre-serialised String. A JSON string written into a JSONB
     * column arrives escaped and no `->>` can read into it, which is the
     * double-encoding defect TASK-096 Stage B hit with this exact mapping.
     */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "detail", updatable = false)
    private Map<String, Object> detail;

    /** WHEN IT HAPPENED, from the source event — not when we consumed it. */
    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected OrderSagaStep() {
        // required by JPA
    }

    public OrderSagaStep(UUID orderId,
                         SagaStep step,
                         SagaOutcome outcome,
                         UUID variantId,
                         UUID sourceEventId,
                         Map<String, Object> detail,
                         Instant occurredAt) {
        this.orderId = orderId;
        this.step = step;
        this.outcome = outcome;
        this.variantId = variantId;
        this.sourceEventId = sourceEventId;
        this.detail = detail;
        this.occurredAt = occurredAt;
    }

    /**
     * created_at is stamped here; occurred_at NEVER is.
     *
     * The distinction is the whole reason both columns exist. TASK-096 Stage B's
     * AuditLog stamped its only timestamp unconditionally and would have made
     * every consumed row read as if the action happened at catch-up time. Here
     * occurredAt is a constructor argument and this method cannot touch it, so
     * that mistake is not available.
     */
    @PrePersist
    void onCreate() {
        this.createdAt = Instant.now();

        // A step taken by this service, with no event behind it, happens now.
        // Still not assigned in the constructor: a saga step recorded from an
        // event must carry the event's time, and defaulting there would let a
        // missing occurredAt pass unnoticed.
        if (this.occurredAt == null) {
            this.occurredAt = this.createdAt;
        }
    }

    public UUID getId() {
        return id;
    }

    public UUID getOrderId() {
        return orderId;
    }

    public SagaStep getStep() {
        return step;
    }

    public SagaOutcome getOutcome() {
        return outcome;
    }

    public UUID getVariantId() {
        return variantId;
    }

    public UUID getSourceEventId() {
        return sourceEventId;
    }

    public Map<String, Object> getDetail() {
        return detail;
    }

    public Instant getOccurredAt() {
        return occurredAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
