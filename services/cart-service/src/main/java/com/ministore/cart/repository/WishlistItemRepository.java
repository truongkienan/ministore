package com.ministore.cart.repository;

import com.ministore.cart.domain.WishlistItem;
import com.ministore.cart.domain.WishlistItemId;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface WishlistItemRepository extends JpaRepository<WishlistItem, WishlistItemId> {

    /**
     * Oldest first, so a wishlist renders in the order things were saved. The
     * table has no updated_at, so createdAt is the only ordering available —
     * which is fine, because an entry is never edited.
     */
    List<WishlistItem> findByWishlistIdOrderByCreatedAtAsc(UUID wishlistId);

    boolean existsByWishlistIdAndVariantId(UUID wishlistId, UUID variantId);

    long deleteByWishlistIdAndVariantId(UUID wishlistId, UUID variantId);
}
