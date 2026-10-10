package com.ministore.inventory.web.dto;

import com.ministore.inventory.domain.Inventory;

import java.time.Instant;
import java.util.UUID;

/**
 * No product name here, deliberately. catalog-service owns variants, and
 * inventory must never query its database — database-design.md says the shop
 * page "is assembled by calling both services and joining in the API layer".
 * The dashboard resolves names the same way.
 */
public record StockResponse(
    UUID variantId,
    UUID warehouseId,
    String warehouseCode,
    int quantityOnHand,
    int quantityReserved,
    int available,
    int reorderLevel,
    boolean belowReorderLevel,
    long version,
    Instant updatedAt
) {
    public static StockResponse of(Inventory inventory, String warehouseCode) {
        return new StockResponse(
            inventory.getVariantId(),
            inventory.getWarehouseId(),
            warehouseCode,
            inventory.getQuantityOnHand(),
            inventory.getQuantityReserved(),
            inventory.available(),
            inventory.getReorderLevel(),
            inventory.belowReorderLevel(),
            inventory.getVersion(),
            inventory.getUpdatedAt());
    }
}
