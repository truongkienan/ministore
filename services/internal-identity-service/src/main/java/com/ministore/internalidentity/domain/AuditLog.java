package com.ministore.internalidentity.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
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
 * Append-only. No updated_at, no setters, and actor_id deliberately carries no
 * foreign key — actor_username is a snapshot so the trail survives deleting the
 * account it describes, and so a failed login can name a username that may not
 * correspond to any account at all.
 */
@Entity
@Table(name = "audit_logs")
public class AuditLog {

    @Id
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @Column(name = "actor_id")
    private UUID actorId;

    @Column(name = "actor_username", length = 50)
    private String actorUsername;

    @Column(nullable = false, length = 100)
    private String action;

    @Column(name = "resource_type", nullable = false, length = 50)
    private String resourceType;

    @Column(name = "resource_id", length = 100)
    private String resourceId;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "before_state")
    private Map<String, Object> beforeState;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "after_state")
    private Map<String, Object> afterState;

    @JdbcTypeCode(SqlTypes.INET)
    @Column(name = "ip_address")
    private String ipAddress;

    @Column(name = "user_agent", length = 255)
    private String userAgent;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    /**
     * The envelope eventId of the Kafka record that produced this row, NULL for
     * rows this service writes for its own operations — TASK-096 Stage B.
     *
     * Uniquely indexed, so at-least-once delivery cannot produce a duplicate
     * audit record. PostgreSQL permits many NULLs in a unique index, which is
     * what lets locally-written rows stay unconstrained.
     */
    @Column(name = "source_event_id", updatable = false)
    private UUID sourceEventId;

    protected AuditLog() {
        // required by JPA
    }

    public AuditLog(UUID actorId, String actorUsername, String action,
                    String resourceType, String resourceId,
                    Map<String, Object> beforeState, Map<String, Object> afterState,
                    String ipAddress, String userAgent) {
        this.actorId = actorId;
        this.actorUsername = actorUsername;
        this.action = action;
        this.resourceType = resourceType;
        this.resourceId = resourceId;
        this.beforeState = beforeState;
        this.afterState = afterState;
        this.ipAddress = ipAddress;
        this.userAgent = userAgent;
    }

    /**
     * Only stamps createdAt when nothing has set it.
     *
     * A consumed row carries the moment the action HAPPENED, not the moment this
     * service caught up — an unconditional now() here would make every audit row
     * read as if the change occurred when the consumer processed it, which for a
     * trail whose whole purpose is "when did this happen" is a quiet
     * falsification. Locally-written rows set nothing and still get now().
     */
    /**
     * An audit row built from a consumed event rather than a local operation.
     *
     * Takes occurredAt and sourceEventId, which the local constructor has no use
     * for: a local write happens now by definition, and has no event to
     * deduplicate against.
     */
    public static AuditLog fromEvent(UUID sourceEventId,
                                     Instant occurredAt,
                                     UUID actorId,
                                     String actorUsername,
                                     String action,
                                     String resourceType,
                                     String resourceId,
                                     Map<String, Object> beforeState,
                                     Map<String, Object> afterState,
                                     String ipAddress,
                                     String userAgent) {

        AuditLog entry = new AuditLog(actorId, actorUsername, action, resourceType,
            resourceId, beforeState, afterState, ipAddress, userAgent);
        entry.sourceEventId = sourceEventId;
        entry.createdAt = occurredAt;
        return entry;
    }

    @PrePersist
    void onInsert() {
        if (this.createdAt == null) {
            this.createdAt = Instant.now();
        }
    }

    public UUID getSourceEventId() {
        return sourceEventId;
    }

    public UUID getId() {
        return id;
    }

    public UUID getActorId() {
        return actorId;
    }

    public String getActorUsername() {
        return actorUsername;
    }

    public String getAction() {
        return action;
    }

    public String getResourceType() {
        return resourceType;
    }

    public String getResourceId() {
        return resourceId;
    }

    public Map<String, Object> getBeforeState() {
        return beforeState;
    }

    public Map<String, Object> getAfterState() {
        return afterState;
    }

    public String getIpAddress() {
        return ipAddress;
    }

    public String getUserAgent() {
        return userAgent;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
