package com.ministore.cart.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * One saved variant. The composite primary key makes a duplicate impossible by
 * construction rather than by a check someone could forget — the API answers an
 * already-saved variant with a no-op, because a wishlist is a SET and "save
 * this" asserted twice is the same assertion.
 *
 * No updatedAt. Documented exception in database-design.md: an entry is added or
 * removed, never edited.
 */
@Entity
@Table(name = "wishlist_items")
@IdClass(WishlistItemId.class)
public class WishlistItem {

    @Id
    @Column(name = "wishlist_id", nullable = false, updatable = false)
    private UUID wishlistId;

    @Id
    @Column(name = "variant_id", nullable = false, updatable = false)
    private UUID variantId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected WishlistItem() {
        // required by JPA
    }

    public WishlistItem(UUID wishlistId, UUID variantId) {
        this.wishlistId = wishlistId;
        this.variantId = variantId;
        this.createdAt = Instant.now();
    }

    public UUID getWishlistId() {
        return wishlistId;
    }

    public UUID getVariantId() {
        return variantId;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
