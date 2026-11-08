package com.ministore.common.outbox;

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
 * One row per event, written in the same transaction as the change it describes.
 *
 * ONE COPY, SHARED BY FOUR SERVICES — TASK-202. catalog, customer-auth,
 * inventory and order each had their own, and the four differed only in package
 * name, member order, and one real detail noted below. The four `outbox_events`
 * tables are identical after migration — same columns, same types, and an
 * identically named partial index — which is what makes a single mapping
 * possible. catalog adds `correlation_id` in its V7 and customer-auth in its
 * V2; inventory and order have it from their V1.
 *
 * NOT A BUSINESS ENTITY, despite living in common. It is a durable queue row
 * keyed by an opaque aggregate type and id, carrying a JSON payload it never
 * interprets. No service's domain is expressed here, which is what common's
 * "no business entities" rule actually protects against.
 *
 * Each service still owns its own `outbox_events` TABLE in its own database.
 * Sharing the mapping is not sharing the data, and nothing here lets one
 * service read another's rows.
 *
 * The id becomes the envelope's eventId and is therefore every consumer's
 * idempotency key — kafka-events.md relies on that, since Kafka delivers at
 * least once and the relay can publish, crash before stamping published_at, and
 * publish the same row again.
 *
 * payload is a String mapped to JSONB with @JdbcTypeCode(SqlTypes.JSON). It is
 * already serialized JSON, so the driver inserts it as-is rather than
 * re-encoding a String into a JSON string.
 *
 * REQUIRES @EntityScan IN EVERY SERVICE THAT USES IT. Boot scans for entities
 * from the application class's own package, which never contains
 * com.ministore.common.outbox. Worse, declaring @EntityScan DISABLES that
 * default, so the annotation must list the service's own package too or every
 * one of its existing entities disappears with "Not a managed type".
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
        // Captured here, on the request thread. The relay cannot recover it later.
        this.correlationId = CorrelationId.current();
    }

    /**
     * @PrePersist rather than the constructor, which is the one real difference
     * between the four copies this replaces: customer-auth-service assigned
     * createdAt in its constructor. Both worked, because the column also
     * carries DEFAULT now(), but @PrePersist was three copies to one and it
     * stamps rows however they were built — including any path that does not go
     * through this constructor.
     */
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
