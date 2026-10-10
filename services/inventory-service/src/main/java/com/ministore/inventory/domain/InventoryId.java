package com.ministore.inventory.domain;

import java.io.Serializable;
import java.util.Objects;
import java.util.UUID;

/**
 * Composite key for inventories. @IdClass rather than @EmbeddedId so variantId
 * and warehouseId stay directly on the entity and read as ordinary fields.
 *
 * JPA requires this to be Serializable with equals and hashCode — the
 * persistence context uses it to identify a row, and getting it wrong means
 * Hibernate silently treats two references to the same stock row as different
 * objects.
 */
public class InventoryId implements Serializable {

    private UUID variantId;
    private UUID warehouseId;

    public InventoryId() {
    }

    public InventoryId(UUID variantId, UUID warehouseId) {
        this.variantId = variantId;
        this.warehouseId = warehouseId;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof InventoryId that)) {
            return false;
        }
        return Objects.equals(variantId, that.variantId)
            && Objects.equals(warehouseId, that.warehouseId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(variantId, warehouseId);
    }
}
