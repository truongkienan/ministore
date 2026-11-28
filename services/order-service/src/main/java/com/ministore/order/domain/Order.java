package com.ministore.order.domain;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import org.hibernate.annotations.UuidGenerator;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * A financial record of what happened, not a view onto current data.
 *
 * Almost every column here is a SNAPSHOT, and that is the point —
 * database-design.md: without it, "editing a product name rewrites every past
 * invoice, and a price change next month silently changes what a customer paid
 * last month. Order history would become fiction."
 *
 * The exact inverse of the cart's never-price rule, for the inverse reason: a
 * cart must never show a stale price, an order must never change the price the
 * customer agreed to.
 *
 * No setters for the snapshot fields. Everything is supplied once through the
 * constructor from a CheckoutQuote, because a snapshot that can be edited is not
 * a snapshot. Only `status` changes after creation, and only via TASK-093's
 * transitions — which is why that one has a mutator and nothing else does.
 */
@Entity
@Table(name = "orders")
public class Order {

    @Id
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @Column(name = "order_number", nullable = false, updatable = false, length = 20)
    private String orderNumber;

    /**
     * Client-supplied, unique per customer. See V2's comment: the unique index
     * is the duplicate check, not a lookup done before inserting.
     */
    @Column(name = "idempotency_key", nullable = false, updatable = false, length = 64)
    private String idempotencyKey;

    /** No FK: customers live in customer-service's database. */
    @Column(name = "customer_id", nullable = false, updatable = false)
    private UUID customerId;

    @Column(name = "customer_email", nullable = false, updatable = false)
    private String customerEmail;

    @Column(name = "customer_name", nullable = false, updatable = false)
    private String customerName;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 30)
    private OrderStatus status;

    @Enumerated(EnumType.STRING)
    @Column(name = "payment_method", nullable = false, updatable = false, length = 20)
    private PaymentMethod paymentMethod;

    @Column(name = "currency", nullable = false, updatable = false, length = 3)
    private String currency;

    @Column(name = "subtotal_amount", nullable = false, updatable = false, precision = 19, scale = 4)
    private BigDecimal subtotalAmount;

    @Column(name = "shipping_amount", nullable = false, updatable = false, precision = 19, scale = 4)
    private BigDecimal shippingAmount;

    @Column(name = "discount_amount", nullable = false, updatable = false, precision = 19, scale = 4)
    private BigDecimal discountAmount;

    @Column(name = "total_amount", nullable = false, updatable = false, precision = 19, scale = 4)
    private BigDecimal totalAmount;

    // The shipping address as plain text. This entity references no address id at
    // all: customer_addresses rows can be edited or deleted, and a past order
    // must not change when they are.
    @Column(name = "shipping_recipient_name", nullable = false, updatable = false, length = 150)
    private String shippingRecipientName;

    @Column(name = "shipping_phone", nullable = false, updatable = false, length = 20)
    private String shippingPhone;

    @Column(name = "shipping_line1", nullable = false, updatable = false)
    private String shippingLine1;

    @Column(name = "shipping_ward_name", nullable = false, updatable = false, length = 100)
    private String shippingWardName;

    @Column(name = "shipping_province_name", nullable = false, updatable = false, length = 100)
    private String shippingProvinceName;

    @Column(name = "shipping_country_name", nullable = false, updatable = false, length = 100)
    private String shippingCountryName;

    /** Analytics only, nullable, no FK — wards live in address-service. */
    @Column(name = "shipping_ward_code", updatable = false)
    private Integer shippingWardCode;

    @Column(name = "placed_at", nullable = false, updatable = false)
    private Instant placedAt;

    /**
     * When this order reached DELIVERED, or null if it never has — TASK-207.
     *
     * NOT updatable = false, unlike placedAt: it starts null and is written
     * once, on the transition into DELIVERED. But it is never CLEARED, because
     * it records that delivery happened rather than the current status — an
     * order that is PAID after delivery still has it set, and that is precisely
     * the fact the state machine needs.
     *
     * Its reason for existing: OrderTransition is keyed on the current status
     * alone, so without this it cannot tell PAID-after-PENDING (where CONFIRMED
     * and CANCELLED must stay legal) from PAID-after-DELIVERED (where nothing
     * may follow). The alternative was reading order_status_history from a pure
     * class; `placedAt` already denormalises a lifecycle moment for the same
     * reason.
     */
    @Column(name = "delivered_at")
    private Instant deliveredAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /**
     * Cascaded, because an order item has no life of its own — the schema says
     * the same with ON DELETE CASCADE. orphanRemoval is deliberately absent: a
     * line is never removed from a placed order, and enabling it would make that
     * possible by accident.
     */
    @OneToMany(mappedBy = "order", cascade = CascadeType.ALL)
    private List<OrderItem> items = new ArrayList<>();

    protected Order() {
        // required by JPA
    }

    /**
     * Every value arrives from a CheckoutQuote, which is the only thing that
     * computes them. Long, and deliberately not shortened by taking the quote
     * itself: this module's domain must not depend on the service layer that
     * produced it, and an entity that knows what a "quote" is has the dependency
     * pointing the wrong way.
     */
    public Order(String orderNumber,
                 String idempotencyKey,
                 UUID customerId,
                 String customerEmail,
                 String customerName,
                 PaymentMethod paymentMethod,
                 String currency,
                 BigDecimal subtotalAmount,
                 BigDecimal shippingAmount,
                 BigDecimal discountAmount,
                 BigDecimal totalAmount,
                 String shippingRecipientName,
                 String shippingPhone,
                 String shippingLine1,
                 String shippingWardName,
                 String shippingProvinceName,
                 String shippingCountryName,
                 Integer shippingWardCode) {

        this.orderNumber = orderNumber;
        this.idempotencyKey = idempotencyKey;
        this.customerId = customerId;
        this.customerEmail = customerEmail;
        this.customerName = customerName;
        this.paymentMethod = paymentMethod;
        this.currency = currency;
        this.subtotalAmount = subtotalAmount;
        this.shippingAmount = shippingAmount;
        this.discountAmount = discountAmount;
        this.totalAmount = totalAmount;
        this.shippingRecipientName = shippingRecipientName;
        this.shippingPhone = shippingPhone;
        this.shippingLine1 = shippingLine1;
        this.shippingWardName = shippingWardName;
        this.shippingProvinceName = shippingProvinceName;
        this.shippingCountryName = shippingCountryName;
        this.shippingWardCode = shippingWardCode;

        // Not a parameter. PENDING is the only status an order can be created
        // in, and accepting it from a caller would let a bug create one already
        // PAID.
        this.status = OrderStatus.PENDING;
    }

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        this.createdAt = now;
        this.updatedAt = now;

        // placed_at is when the order was placed, which for a newly created
        // order is now. Set here rather than in the constructor so it reflects
        // the commit attempt rather than object construction — the two differ by
        // however long validation's five upstream calls took.
        if (this.placedAt == null) {
            this.placedAt = now;
        }
    }

    @PreUpdate
    void onUpdate() {
        this.updatedAt = Instant.now();
    }

    /**
     * Keeps both sides of the association consistent. Callers must use this
     * rather than getItems().add(...) — which they cannot, because the getter
     * returns an unmodifiable view.
     */
    public void addItem(OrderItem item) {
        items.add(item);
        item.attachTo(this);
    }

    /**
     * TASK-093 owns the transition RULES; this only performs one.
     *
     * EXCEPT for the delivery stamp, which is recorded here rather than by a
     * caller — TASK-207. Leaving it to callers would mean every path that can
     * reach DELIVERED has to remember, and the one that forgets produces an
     * order that is cancellable after delivery with nothing to show why.
     *
     * Written once and never cleared. A second arrival at DELIVERED keeps the
     * first timestamp, matching the migration's backfill, which takes MIN for
     * the same reason: the first delivery is what makes the order
     * undeliverable-again.
     */
    public void changeStatusTo(OrderStatus next) {
        this.status = next;
        if (next == OrderStatus.DELIVERED && this.deliveredAt == null) {
            this.deliveredAt = Instant.now();
        }
    }

    /** Whether this order has ever been delivered, regardless of its status now. */
    public boolean hasBeenDelivered() {
        return deliveredAt != null;
    }

    public UUID getId() {
        return id;
    }

    public String getOrderNumber() {
        return orderNumber;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public UUID getCustomerId() {
        return customerId;
    }

    public String getCustomerEmail() {
        return customerEmail;
    }

    public String getCustomerName() {
        return customerName;
    }

    public OrderStatus getStatus() {
        return status;
    }

    public PaymentMethod getPaymentMethod() {
        return paymentMethod;
    }

    public String getCurrency() {
        return currency;
    }

    public BigDecimal getSubtotalAmount() {
        return subtotalAmount;
    }

    public BigDecimal getShippingAmount() {
        return shippingAmount;
    }

    public BigDecimal getDiscountAmount() {
        return discountAmount;
    }

    public BigDecimal getTotalAmount() {
        return totalAmount;
    }

    public String getShippingRecipientName() {
        return shippingRecipientName;
    }

    public String getShippingPhone() {
        return shippingPhone;
    }

    public String getShippingLine1() {
        return shippingLine1;
    }

    public String getShippingWardName() {
        return shippingWardName;
    }

    public String getShippingProvinceName() {
        return shippingProvinceName;
    }

    public String getShippingCountryName() {
        return shippingCountryName;
    }

    public Integer getShippingWardCode() {
        return shippingWardCode;
    }

    public Instant getDeliveredAt() {
        return deliveredAt;
    }

    public Instant getPlacedAt() {
        return placedAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public List<OrderItem> getItems() {
        return Collections.unmodifiableList(items);
    }
}
