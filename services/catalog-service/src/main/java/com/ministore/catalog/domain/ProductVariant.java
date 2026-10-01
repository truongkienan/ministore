package com.ministore.catalog.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UuidGenerator;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * product_id is a plain UUID for the same reason Category.parent_id is — nothing
 * navigates to the Product object and an association would only add a proxy.
 *
 * attributes maps to JSONB through @JdbcTypeCode(SqlTypes.JSON) over a Map, not a
 * String. A String would be serialized as a JSON string containing JSON, so
 * {"weight":"1kg"} would be stored as "{\"weight\":\"1kg\"}" and the GIN
 * containment index would never match anything.
 */
@Entity
@Table(name = "product_variants")
public class ProductVariant {

    @Id
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @Column(name = "product_id", nullable = false)
    private UUID productId;

    @Column(nullable = false, length = 64)
    private String sku;

    @Column(length = 150)
    private String name;

    @Column(nullable = false, precision = 19, scale = 4)
    private BigDecimal price;

    @Column(nullable = false, length = 3, columnDefinition = "char(3)")
    private String currency;

    @Column(name = "compare_at_price", precision = 19, scale = 4)
    private BigDecimal compareAtPrice;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, columnDefinition = "jsonb")
    private Map<String, Object> attributes = new LinkedHashMap<>();

    @Column(name = "is_default", nullable = false)
    private boolean defaultVariant;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected ProductVariant() {
        // required by JPA
    }

    public ProductVariant(UUID productId, String sku, String name, BigDecimal price,
                          String currency, BigDecimal compareAtPrice,
                          Map<String, Object> attributes, boolean defaultVariant) {
        this.productId = productId;
        this.sku = sku;
        this.name = name;
        this.price = price;
        this.currency = currency;
        this.compareAtPrice = compareAtPrice;
        this.attributes = attributes == null ? new LinkedHashMap<>() : attributes;
        this.defaultVariant = defaultVariant;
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

    public void rename(String name) {
        this.name = name;
    }

    public void reprice(BigDecimal price, BigDecimal compareAtPrice) {
        this.price = price;
        this.compareAtPrice = compareAtPrice;
    }

    public void describeAs(Map<String, Object> attributes) {
        this.attributes = attributes == null ? new LinkedHashMap<>() : attributes;
    }

    public void makeDefault(boolean defaultVariant) {
        this.defaultVariant = defaultVariant;
    }

    public UUID getId() {
        return id;
    }

    public UUID getProductId() {
        return productId;
    }

    public String getSku() {
        return sku;
    }

    public String getName() {
        return name;
    }

    public BigDecimal getPrice() {
        return price;
    }

    public String getCurrency() {
        return currency;
    }

    public BigDecimal getCompareAtPrice() {
        return compareAtPrice;
    }

    public Map<String, Object> getAttributes() {
        return attributes;
    }

    public boolean isDefaultVariant() {
        return defaultVariant;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
