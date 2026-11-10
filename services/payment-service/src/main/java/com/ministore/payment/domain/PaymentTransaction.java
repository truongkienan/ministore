package com.ministore.payment.domain;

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

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * One interaction with a payment provider, appended and never changed.
 *
 * `payments` holds the current state; this holds how it got there.
 *
 * NO @PreUpdate AND NO updated_at, matching the table. An append-only ledger
 * row is never modified, so a column claiming otherwise would be a lie —
 * database-design.md records that as a deliberate exception to the
 * standard-columns convention rather than an oversight.
 *
 * NO @ManyToOne to Payment. The foreign key is ON DELETE RESTRICT and the only
 * access pattern is "this payment's history in order", which a plain UUID plus
 * the (payment_id, created_at) index serves without inviting a lazy-loading
 * surprise inside a Kafka listener.
 *
 * provider_response is a String mapped to JSONB with @JdbcTypeCode(SqlTypes.JSON)
 * — already-serialised JSON, inserted as-is rather than re-encoded into a JSON
 * string. The same mapping OutboxEvent.payload uses, for the same reason.
 */
@Entity
@Table(name = "payment_transactions")
public class PaymentTransaction {

    @Id
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @Column(name = "payment_id", nullable = false, updatable = false)
    private UUID paymentId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20, updatable = false)
    private TransactionType type;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20, updatable = false)
    private TransactionStatus status;

    @Column(nullable = false, precision = 19, scale = 4, updatable = false)
    private BigDecimal amount;

    /**
     * NULL for a COD capture, which has no provider — and that is why
     * uq_payment_transactions_provider_ref is a PARTIAL unique index. Two COD
     * captures with no reference must be able to coexist, which is the opposite
     * of what TASK-096 needed from NULLS NOT DISTINCT on order_saga_steps.
     */
    @Column(name = "provider_reference", length = 100, updatable = false)
    private String providerReference;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "provider_response", columnDefinition = "jsonb", updatable = false)
    private String providerResponse;

    @Column(name = "error_code", length = 50, updatable = false)
    private String errorCode;

    @Column(name = "error_message", length = 500, updatable = false)
    private String errorMessage;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected PaymentTransaction() {
        // required by JPA
    }

    public PaymentTransaction(UUID paymentId, TransactionType type, TransactionStatus status,
                              BigDecimal amount, String providerReference,
                              String providerResponse) {
        this.paymentId = paymentId;
        this.type = type;
        this.status = status;
        this.amount = amount;
        this.providerReference = providerReference;
        this.providerResponse = providerResponse;
    }

    /** A successful capture with no provider behind it — the COD case. */
    public static PaymentTransaction codCapture(UUID paymentId, BigDecimal amount) {
        return new PaymentTransaction(paymentId, TransactionType.CAPTURE,
            TransactionStatus.SUCCESS, amount, null, null);
    }

    @PrePersist
    void onCreate() {
        this.createdAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public UUID getPaymentId() {
        return paymentId;
    }

    public TransactionType getType() {
        return type;
    }

    public TransactionStatus getStatus() {
        return status;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public String getProviderReference() {
        return providerReference;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
