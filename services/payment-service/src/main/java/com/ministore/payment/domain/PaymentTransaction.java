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

    /**
     * The PayPal order was created and the payer can now be sent to approve it
     * — TASK-105.
     *
     * Recorded as an AUTHORIZE even though nothing is authorised yet, because
     * `TransactionType` has no CREATE and inventing one would change a column
     * five other things read. AUTHORIZE is the closest true thing: this is the
     * step that precedes money moving, and its `provider_reference` is the
     * PayPal order id every later call needs.
     *
     * **The amount is recorded, not zero.** A reader asking "what did we ask
     * PayPal for" must not have to parse the stored JSON to find out.
     */
    public static PaymentTransaction payPalOrderCreated(UUID paymentId, BigDecimal amount,
                                                        String payPalOrderId, String response) {
        return new PaymentTransaction(paymentId, TransactionType.AUTHORIZE,
            TransactionStatus.SUCCESS, amount, payPalOrderId, response);
    }

    /**
     * A capture PayPal accepted and settled — `COMPLETED`.
     *
     * The reference is the CAPTURE id, not the order id: a refund is issued
     * against the capture, so storing the order id here would leave TASK-107's
     * refund path with nothing to call.
     */
    public static PaymentTransaction payPalCaptured(UUID paymentId, BigDecimal amount,
                                                    String captureId, String response) {
        return new PaymentTransaction(paymentId, TransactionType.CAPTURE,
            TransactionStatus.SUCCESS, amount, captureId, response);
    }

    /**
     * A capture PayPal accepted but has NOT settled — `PENDING`, which in
     * practice means `status_details.reason: ECHECK`.
     *
     * **Recorded as PENDING rather than SUCCESS, and that distinction is the
     * whole point.** A bank-funded PayPal payment is an eCheck: PayPal returns
     * 201 and a capture id, and the money can still be denied days later. A row
     * marked SUCCESS here would make `capturedAmount` and the order's PAID
     * status a lie that nothing would ever correct.
     *
     * TASK-106's webhook is what resolves it, which is why that task's
     * description calls the webhook authoritative rather than the response to
     * this call.
     */
    public static PaymentTransaction payPalCapturePending(UUID paymentId, BigDecimal amount,
                                                          String captureId, String response) {
        return new PaymentTransaction(paymentId, TransactionType.CAPTURE,
            TransactionStatus.PENDING, amount, captureId, response);
    }

    /**
     * PayPal refused a call.
     *
     * `providerReference` is null because a refusal has no id to refer back to,
     * and the error code and message carry what there is to know.
     */
    public static PaymentTransaction payPalFailure(UUID paymentId, TransactionType type,
                                                   BigDecimal amount, String errorCode,
                                                   String errorMessage) {
        PaymentTransaction failed = new PaymentTransaction(paymentId, type,
            TransactionStatus.FAILED, amount, null, null);
        failed.errorCode = errorCode;
        failed.errorMessage = errorMessage == null || errorMessage.length() <= 500
            ? errorMessage
            // error_message is varchar(500); truncating beats a constraint
            // violation that would lose the whole audit row.
            : errorMessage.substring(0, 500);
        return failed;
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
