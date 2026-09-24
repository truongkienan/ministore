package com.ministore.internalidentity.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.UuidGenerator;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "internal_refresh_tokens")
public class InternalRefreshToken {

    @Id
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @Column(name = "internal_user_id", nullable = false)
    private UUID internalUserId;

    @Column(name = "token_hash", nullable = false)
    private String tokenHash;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    @Column(name = "replaced_by")
    private UUID replacedBy;

    @Column(name = "user_agent")
    private String userAgent;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected InternalRefreshToken() {
    }

    public InternalRefreshToken(UUID internalUserId, String tokenHash,
                                Instant expiresAt, String userAgent) {
        this.internalUserId = internalUserId;
        this.tokenHash = tokenHash;
        this.expiresAt = expiresAt;
        this.userAgent = userAgent;
        Instant now = Instant.now();
        this.createdAt = now;
        this.updatedAt = now;
    }

    public boolean isExpired() {
        return expiresAt.isBefore(Instant.now());
    }

    public boolean isRevoked() {
        return revokedAt != null;
    }

    public boolean isUsable() {
        return !isRevoked() && !isExpired();
    }

    /** Retires this token and records which one superseded it. */
    public void replaceWith(UUID successorId) {
        this.revokedAt = Instant.now();
        this.replacedBy = successorId;
        this.updatedAt = this.revokedAt;
    }

    public void revoke() {
        if (this.revokedAt == null) {
            this.revokedAt = Instant.now();
            this.updatedAt = this.revokedAt;
        }
    }

    public UUID getId() {
        return id;
    }

    public UUID getInternalUserId() {
        return internalUserId;
    }

    public UUID getReplacedBy() {
        return replacedBy;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }
}
