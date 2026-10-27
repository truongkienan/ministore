package com.ministore.cart.domain;

import java.io.Serializable;
import java.util.Objects;
import java.util.UUID;

/**
 * Composite key for wishlist_items. @IdClass rather than @EmbeddedId so
 * wishlistId and variantId stay directly on the entity and read as ordinary
 * fields — the same shape inventory-service uses for InventoryId.
 *
 * JPA requires this to be Serializable with equals and hashCode: the
 * persistence context uses it to identify a row, and getting it wrong means
 * Hibernate silently treats two references to the same item as different
 * objects.
 */
public class WishlistItemId implements Serializable {

    private UUID wishlistId;
    private UUID variantId;

    public WishlistItemId() {
    }

    public WishlistItemId(UUID wishlistId, UUID variantId) {
        this.wishlistId = wishlistId;
        this.variantId = variantId;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof WishlistItemId that)) {
            return false;
        }
        return Objects.equals(wishlistId, that.wishlistId)
            && Objects.equals(variantId, that.variantId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(wishlistId, variantId);
    }
}
