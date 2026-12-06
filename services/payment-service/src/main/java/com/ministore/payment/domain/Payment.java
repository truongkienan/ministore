package com.ministore.payment.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import org.hibernate.annotations.UuidGenerator;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * The current financial state of one order — TASK-102's schema, TASK-103's
 * first writer.
 *
 * One row per order, enforced by uq_payments_order rather than by care. The
 * constraints that protect the money live in the database and are tested there;
 * this class is the mapping, not the guarantee.
 *
 * NO relation to an Order entity, because there isn't one here: orders live in
 * order-service's database. order_id and customer_id are plain UUIDs with no
 * foreign key, and order_number is a snapshot so support can find a payment by
 * the number a customer quotes without a cross-service call.
 */
@Entity
@Table(name = "payments")
public class Payment {

    @Id
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @Column(name = "order_id", nullable = false, updatable = false)
    private UUID orderId;

    @Column(name = "order_number", nullable = false, length = 20, updatable = false)
    private String orderNumber;

    @Column(name = "customer_id", nullable = false, updatable = false)
    private UUID customerId;

    @Column(name = "method_code", nullable = false, length = 20, updatable = false)
    private String methodCode;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private PaymentStatus status;

    @Column(nullable = false, length = 3, updatable = false)
    private String currency;

    @Column(nullable = false, precision = 19, scale = 4, updatable = false)
    private BigDecimal amount;

    @Column(name = "captured_amount", nullable = false, precision = 19, scale = 4)
    private BigDecimal capturedAmount = BigDecimal.ZERO;

    @Column(name = "refunded_amount", nullable = false, precision = 19, scale = 4)
    private BigDecimal refundedAmount = BigDecimal.ZERO;

    @Column(name = "provider_reference", length = 100)
    private String providerReference;

    /**
     * NOT updatable, and the UNIQUE index on it is the anti-double-charge
     * guarantee. For a COD payment there is no client to generate one, so
     * TASK-103 derives it from the order id — a redelivered OrderCreated then
     * produces the same key and the duplicate insert fails, which is exactly
     * the behaviour wanted.
     */
    @Column(name = "idempotency_key", nullable = false, length = 100, updatable = false)
    private String idempotencyKey;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Payment() {
        // required by JPA
    }

    public Payment(UUID orderId, String orderNumber, UUID customerId, String methodCode,
                   String currency, BigDecimal amount, String idempotencyKey) {
        this.orderId = orderId;
        this.orderNumber = orderNumber;
        this.customerId = customerId;
        this.methodCode = methodCode;
        this.currency = currency;
        this.amount = amount;
        this.idempotencyKey = idempotencyKey;
        this.status = PaymentStatus.PENDING;
    }

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        this.createdAt = now;
        this.updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        this.updatedAt = Instant.now();
    }

    /**
     * Cash collected at the door.
     *
     * Sets captured_amount to the FULL amount rather than adding to it: COD is
     * collected once, in full, by a human. A partial COD collection is not a
     * thing this project models, and the CHECK constraint would reject an
     * overshoot anyway.
     *
     * Returns false when already CAPTURED, so a redelivered OrderDelivered is a
     * no-op rather than a second capture — Kafka is at-least-once and this is
     * the in-process half of that defence; uq_payment_transactions_provider_ref
     * is the database half.
     */
    public boolean captureInFull() {
        if (status == PaymentStatus.CAPTURED) {
            return false;
        }
        this.status = PaymentStatus.CAPTURED;
        this.capturedAmount = this.amount;
        return true;
    }

    // =====================================================================
    //  PayPal — TASK-105
    // =====================================================================

    /**
     * A PayPal order exists and the payer can be sent to approve it.
     *
     * The status stays PENDING: nothing has been authorised and no money has
     * moved. What changes is that we now have a `provider_reference` to call
     * PayPal back with.
     *
     * Returns the existing reference when there already is one, so a shopper
     * who reloads the checkout is sent to the SAME PayPal order rather than
     * accumulating abandoned ones — PayPal keeps unapproved orders alive, and a
     * second create would also strand the first with no way to tidy it up.
     */
    public boolean recordPayPalOrder(String payPalOrderId) {
        if (this.providerReference != null) {
            return false;
        }
        this.providerReference = payPalOrderId;
        return true;
    }

    /**
     * The capture settled — PayPal said `COMPLETED`.
     *
     * Sets `capturedAmount` to the full amount for the same reason
     * `captureInFull` does: this project does not model partial capture, and
     * `ck_payments_captured_within_amount` would reject an overshoot.
     *
     * Returns false when already CAPTURED so a replayed webhook or a retried
     * request is a no-op — TASK-106 will deliver the same event more than once,
     * because PayPal's webhooks are at-least-once exactly as Kafka is.
     */
    public boolean completeCapture() {
        if (status == PaymentStatus.CAPTURED) {
            return false;
        }
        this.status = PaymentStatus.CAPTURED;
        this.capturedAmount = this.amount;
        return true;
    }

    /**
     * PayPal accepted the capture but has NOT settled it — `PENDING`, meaning
     * an eCheck.
     *
     * **This is deliberately NOT `CAPTURED`, and it is the single most
     * important distinction in this class.** A bank-funded PayPal payment
     * returns 201 with a capture id and can still be denied days later.
     * Treating it as captured would mark the order PAID, release it for
     * despatch, and leave nothing to correct the record when the money never
     * arrives.
     *
     * AUTHORIZED is the honest state: the payer has committed, the funds have
     * not landed. TASK-106's webhook moves it to CAPTURED or FAILED.
     */
    public boolean awaitSettlement() {
        if (status == PaymentStatus.CAPTURED) {
            return false;
        }
        this.status = PaymentStatus.AUTHORIZED;
        return true;
    }

    /**
     * The payment failed and will not be retried under this record.
     *
     * Refuses to overwrite a CAPTURED payment: money has already moved, and a
     * late failure notification must not erase that. Such a case is a refund,
     * which TASK-107 owns.
     */
    /**
     * Money that had settled has gone back — TASK-107.
     *
     * Only a CAPTURED payment can be refunded, which is not pedantry: a
     * refund against a payment that never collected would record money
     * leaving that never arrived, and `ck_payments_refunded_within_captured`
     * would refuse the row anyway.
     *
     * Adds rather than sets, because PayPal allows PARTIAL refunds and more
     * than one of them. The status flips to REFUNDED on any refund, including
     * a partial one — `refundedAmount` is what says how much, and a separate
     * PARTIALLY_REFUNDED state would be a fifth thing for every consumer to
     * handle for no decision it changes.
     */
    public boolean refund(java.math.BigDecimal amount) {
        if (status != PaymentStatus.CAPTURED && status != PaymentStatus.REFUNDED) {
            return false;
        }
        java.math.BigDecimal total = this.refundedAmount.add(amount);
        if (total.compareTo(this.capturedAmount) > 0) {
            return false;
        }
        this.refundedAmount = total;
        this.status = PaymentStatus.REFUNDED;
        return true;
    }

    public boolean fail() {
        if (status == PaymentStatus.CAPTURED || status == PaymentStatus.REFUNDED) {
            return false;
        }
        this.status = PaymentStatus.FAILED;
        return true;
    }

    public UUID getId() {
        return id;
    }

    public UUID getOrderId() {
        return orderId;
    }

    public String getOrderNumber() {
        return orderNumber;
    }

    public UUID getCustomerId() {
        return customerId;
    }

    public String getMethodCode() {
        return methodCode;
    }

    public PaymentStatus getStatus() {
        return status;
    }

    public String getCurrency() {
        return currency;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public BigDecimal getCapturedAmount() {
        return capturedAmount;
    }

    public BigDecimal getRefundedAmount() {
        return refundedAmount;
    }

    public String getProviderReference() {
        return providerReference;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
