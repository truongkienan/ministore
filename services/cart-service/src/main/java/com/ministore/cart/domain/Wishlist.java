package com.ministore.cart.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * cart-service's first JPA entity, TASK-087. Carts are not here and never will
 * be — Q-006 put them in Redis because they are high-write and disposable,
 * while a wishlist is long-lived and must never expire.
 *
 * `customerId` carries no foreign key: customers live in customer-service's
 * database, and a cross-service FK is forbidden. It is validated by the
 * authenticated subject rather than by the database.
 */
@Entity
@Table(name = "wishlists")
public class Wishlist {

    /** The default name, which TASK-087 is the only caller of. */
    public static final String DEFAULT_NAME = "My Wishlist";

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "customer_id", nullable = false, updatable = false)
    private UUID customerId;

    @Column(name = "name", nullable = false, length = 100)
    private String name;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Wishlist() {
        // required by JPA
    }

    public Wishlist(UUID customerId, String name) {
        // UUID v7 would be better for index locality, but the project has no
        // generator for it and random() is what every other table ends up with
        // through gen_random_uuid(). Consistency beats a micro-optimisation on a
        // table this small.
        this.id = UUID.randomUUID();
        this.customerId = customerId;
        this.name = name;
        Instant now = Instant.now();
        this.createdAt = now;
        this.updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        this.updatedAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public UUID getCustomerId() {
        return customerId;
    }

    public String getName() {
        return name;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
