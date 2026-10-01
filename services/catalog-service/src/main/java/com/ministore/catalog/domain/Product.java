package com.ministore.catalog.domain;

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
 * search_vector is deliberately NOT mapped. It is GENERATED ALWAYS AS ... STORED,
 * so PostgreSQL computes it on every write and rejects any attempt to supply a
 * value. Mapping it would make Hibernate include it in INSERT and UPDATE
 * statements and every write would fail. TASK-066 reads it through a native
 * query, which needs no mapping at all.
 *
 * average_rating and review_count are denormalized from product_reviews and are
 * maintained by that feature, not here — no setters.
 */
@Entity
@Table(name = "products")
public class Product {

    @Id
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @Column(nullable = false, length = 200)
    private String name;

    @Column(nullable = false, length = 220)
    private String slug;

    @Column(columnDefinition = "text")
    private String description;

    @Column(name = "unit_code", nullable = false, length = 10)
    private String unitCode;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private ProductStatus status = ProductStatus.DRAFT;

    @Column(name = "average_rating", nullable = false, insertable = false, updatable = false)
    private BigDecimal averageRating = BigDecimal.ZERO;

    @Column(name = "review_count", nullable = false, insertable = false, updatable = false)
    private int reviewCount;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Product() {
        // required by JPA
    }

    public Product(String name, String slug, String description, String unitCode) {
        this.name = name;
        this.slug = slug;
        this.description = description;
        this.unitCode = unitCode;
        this.status = ProductStatus.DRAFT;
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

    public void reslug(String slug) {
        this.slug = slug;
    }

    public void describe(String description) {
        this.description = description;
    }

    public void measureIn(String unitCode) {
        this.unitCode = unitCode;
    }

    public void changeStatus(ProductStatus status) {
        this.status = status;
    }

    public UUID getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public String getSlug() {
        return slug;
    }

    public String getDescription() {
        return description;
    }

    public String getUnitCode() {
        return unitCode;
    }

    public ProductStatus getStatus() {
        return status;
    }

    public BigDecimal getAverageRating() {
        return averageRating;
    }

    public int getReviewCount() {
        return reviewCount;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
