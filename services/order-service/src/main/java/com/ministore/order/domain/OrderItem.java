package com.ministore.order.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import org.hibernate.annotations.UuidGenerator;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * One line of a placed order, every field frozen at checkout.
 *
 * product_lookup.proto carries sku, product_name, variant_name, unit_code and
 * price precisely so this can snapshot all five — its own comment says so.
 *
 * No `updated_at` and no mutators at all. A documented exception in
 * database-design.md: an order line is never edited after placement, so there is
 * nothing for a timestamp to record.
 */
@Entity
@Table(name = "order_items")
public class OrderItem {

    @Id
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    /**
     * LAZY, and that matters here. An order is loaded to render a line; a line
     * is never loaded to find its order. EAGER would make every item fetch pull
     * the whole order back, which is the default most JPA performance complaints
     * trace to.
     */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "order_id", nullable = false, updatable = false)
    private Order order;

    /**
     * Both ids, for analytics only, neither a foreign key. variantId identifies
     * WHAT was bought — a product has many variants — and the task description's
     * "product id" alone would be ambiguous (Change Log v9.1).
     */
    @Column(name = "variant_id", nullable = false, updatable = false)
    private UUID variantId;

    @Column(name = "product_id", nullable = false, updatable = false)
    private UUID productId;

    @Column(name = "sku", nullable = false, updatable = false, length = 64)
    private String sku;

    @Column(name = "product_name", nullable = false, updatable = false, length = 200)
    private String productName;

    /** Nullable: a product with a single variant need not name it. */
    @Column(name = "variant_name", updatable = false, length = 150)
    private String variantName;

    @Column(name = "unit_code", nullable = false, updatable = false, length = 10)
    private String unitCode;

    @Column(name = "unit_price", nullable = false, updatable = false, precision = 19, scale = 4)
    private BigDecimal unitPrice;

    @Column(name = "quantity", nullable = false, updatable = false)
    private int quantity;

    /**
     * Frozen, not recomputed. database-design.md: "if rounding rules or tax
     * handling ever change, last year's totals must stay exactly as charged."
     * ck_order_items_line_total enforces line_total = unit_price * quantity in
     * the database, so a mismatch is a constraint violation at commit rather
     * than a wrong number nobody notices.
     */
    @Column(name = "line_total", nullable = false, updatable = false, precision = 19, scale = 4)
    private BigDecimal lineTotal;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected OrderItem() {
        // required by JPA
    }

    public OrderItem(UUID variantId,
                     UUID productId,
                     String sku,
                     String productName,
                     String variantName,
                     String unitCode,
                     BigDecimal unitPrice,
                     int quantity,
                     BigDecimal lineTotal) {

        this.variantId = variantId;
        this.productId = productId;
        this.sku = sku;
        this.productName = productName;
        this.variantName = variantName;
        this.unitCode = unitCode;
        this.unitPrice = unitPrice;
        this.quantity = quantity;
        this.lineTotal = lineTotal;
    }

    @PrePersist
    void onCreate() {
        this.createdAt = Instant.now();
    }

    /** Package-private: only Order.addItem sets this, keeping both sides in step. */
    void attachTo(Order order) {
        this.order = order;
    }

    public UUID getId() {
        return id;
    }

    public Order getOrder() {
        return order;
    }

    public UUID getVariantId() {
        return variantId;
    }

    public UUID getProductId() {
        return productId;
    }

    public String getSku() {
        return sku;
    }

    public String getProductName() {
        return productName;
    }

    public String getVariantName() {
        return variantName;
    }

    public String getUnitCode() {
        return unitCode;
    }

    public BigDecimal getUnitPrice() {
        return unitPrice;
    }

    public int getQuantity() {
        return quantity;
    }

    public BigDecimal getLineTotal() {
        return lineTotal;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
