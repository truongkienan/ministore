package com.ministore.order.domain;

import com.ministore.common.web.CorrelationId;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UuidGenerator;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

/**
 * An event written in the SAME transaction as the thing it describes.
 *
 * That is the whole reason the pattern works: the order and its OrderCreated
 * either both exist or neither does. Publishing to Kafka directly from the
 * service would leave the two able to disagree — an order with no event if the
 * send failed, or an event for an order that rolled back.
 *
 * THE FOURTH COPY of this class. catalog-service, customer-auth-service and
 * inventory-service each have their own, as does each of their OutboxRelay and
 * EventEnvelope. That is well past the extract-at-two rule TASK-199 and
 * TASK-200 established, and the duplication is deliberate rather than
 * overlooked: extracting three services' worth of event plumbing is a larger and
 * riskier job than creating an order, and the relays are not uniform — each
 * names its own topic. TASK-202 carries the extraction so it happens
 * deliberately instead of being squeezed in here.
 */
@Entity
@Table(name = "outbox_events")
public class OutboxEvent {

    @Id
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @Column(name = "aggregate_type", nullable = false, length = 50)
    private String aggregateType;

    @Column(name = "aggregate_id", nullable = false)
    private UUID aggregateId;

    @Column(name = "event_type", nullable = false, length = 100)
    private String eventType;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, columnDefinition = "jsonb")
    private String payload;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "published_at")
    private Instant publishedAt;

    @Column(name = "correlation_id", length = 64)
    private String correlationId;

    protected OutboxEvent() {
        // required by JPA
    }

    public OutboxEvent(String aggregateType, UUID aggregateId, String eventType, String payload) {
        this.aggregateType = aggregateType;
        this.aggregateId = aggregateId;
        this.eventType = eventType;
        this.payload = payload;

        // Captured here, on the request thread. The relay runs on a scheduler
        // with no correlation id of its own and cannot recover this later.
        this.correlationId = CorrelationId.current();
    }

    @PrePersist
    void onCreate() {
        this.createdAt = Instant.now();
    }

    public void markPublished() {
        this.publishedAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public String getAggregateType() {
        return aggregateType;
    }

    public UUID getAggregateId() {
        return aggregateId;
    }

    public String getEventType() {
        return eventType;
    }

    public String getPayload() {
        return payload;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getPublishedAt() {
        return publishedAt;
    }

    public String getCorrelationId() {
        return correlationId;
    }
}
