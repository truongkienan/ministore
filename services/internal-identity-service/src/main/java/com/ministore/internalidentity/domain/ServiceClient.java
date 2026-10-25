package com.ministore.internalidentity.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;

/**
 * A registered caller of the service-token endpoint.
 *
 * No generated id: the primary key is the service's own name, because it
 * becomes the token subject as svc:{clientId}. An audit record then reads
 * "cart-service did this" rather than carrying an opaque uuid.
 */
@Entity
@Table(name = "service_clients")
public class ServiceClient {

    @Id
    @Column(name = "client_id", nullable = false, updatable = false, length = 64)
    private String clientId;

    @Column(name = "secret_hash", nullable = false)
    private String secretHash;

    @Column(name = "display_name", nullable = false, length = 100)
    private String displayName;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "scopes", nullable = false)
    private String[] scopes;

    @Column(name = "status", nullable = false, length = 20)
    private String status;

    @Column(name = "last_issued_at")
    private Instant lastIssuedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected ServiceClient() {
        // required by JPA
    }

    public boolean isActive() {
        return "ACTIVE".equals(status);
    }

    /**
     * Operational, not a credential: the question "is anything still using this
     * client?" is what you need answered before rotating or removing it.
     */
    public void recordIssued() {
        this.lastIssuedAt = Instant.now();
        this.updatedAt = Instant.now();
    }

    public String getClientId() {
        return clientId;
    }

    public String getSecretHash() {
        return secretHash;
    }

    public String getDisplayName() {
        return displayName;
    }

    /** Defensive copy: a mutable array field would let a caller edit the row. */
    public List<String> getScopes() {
        return scopes == null ? List.of() : Arrays.asList(scopes);
    }

    public String getStatus() {
        return status;
    }

    public Instant getLastIssuedAt() {
        return lastIssuedAt;
    }
}
