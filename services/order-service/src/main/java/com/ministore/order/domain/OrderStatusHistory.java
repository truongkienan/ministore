package com.ministore.order.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import org.hibernate.annotations.UuidGenerator;

import java.time.Instant;
import java.util.UUID;

/**
 * One row per status transition, append-only.
 *
 * TASK-093 writes one per change and TASK-095 reads them as the tracking
 * timeline. TASK-092 writes exactly the first: null → PENDING.
 *
 * Deliberately NOT a @ManyToOne to Order, unlike OrderItem. It holds a plain
 * orderId instead, for two reasons. An append-only log should not be reachable
 * as a mutable collection hanging off the aggregate — that is how "append-only"
 * quietly becomes "mostly append-only". And the timeline is read by order id in
 * TASK-095 without loading the order at all, so an association would only add a
 * join nothing wants.
 *
 * The FK still exists in the schema with ON DELETE CASCADE; it is simply not
 * mapped as an object graph.
 */
@Entity
@Table(name = "order_status_history")
public class OrderStatusHistory {

    @Id
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @Column(name = "order_id", nullable = false, updatable = false)
    private UUID orderId;

    /** NULL on the first entry: nothing preceded PENDING. */
    @Enumerated(EnumType.STRING)
    @Column(name = "from_status", updatable = false, length = 30)
    private OrderStatus fromStatus;

    @Enumerated(EnumType.STRING)
    @Column(name = "to_status", nullable = false, updatable = false, length = 30)
    private OrderStatus toStatus;

    @Column(name = "reason", updatable = false)
    private String reason;

    /**
     * An internal user id, 'SYSTEM', or 'CUSTOMER'. A String rather than a UUID
     * because two of the three are not ids, and no FK because internal users
     * live in internal-identity-service.
     */
    @Column(name = "changed_by", updatable = false, length = 100)
    private String changedBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected OrderStatusHistory() {
        // required by JPA
    }

    public OrderStatusHistory(UUID orderId,
                              OrderStatus fromStatus,
                              OrderStatus toStatus,
                              String reason,
                              String changedBy) {
        this.orderId = orderId;
        this.fromStatus = fromStatus;
        this.toStatus = toStatus;
        this.reason = reason;
        this.changedBy = changedBy;
    }

    /**
     * The first entry of an order's timeline. fromStatus is null because nothing
     * preceded PENDING, and the actor is the customer because placing an order is
     * something only they can do.
     */
    public static OrderStatusHistory placed(UUID orderId) {
        return new OrderStatusHistory(orderId, null, OrderStatus.PENDING,
            "Order placed", "CUSTOMER");
    }

    @PrePersist
    void onCreate() {
        this.createdAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public UUID getOrderId() {
        return orderId;
    }

    public OrderStatus getFromStatus() {
        return fromStatus;
    }

    public OrderStatus getToStatus() {
        return toStatus;
    }

    public String getReason() {
        return reason;
    }

    public String getChangedBy() {
        return changedBy;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
