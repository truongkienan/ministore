package com.ministore.inventory.service;

import com.ministore.inventory.domain.Warehouse;
import com.ministore.inventory.event.ProductPayload;
import com.ministore.inventory.event.VariantPayload;
import com.ministore.inventory.repository.InventoryRepository;
import com.ministore.inventory.repository.WarehouseRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * Creates the stock row a new variant needs. Zero on hand: inventory knows the
 * variant exists, not that any units have arrived — that is a RECEIPT.
 *
 * Runs for ProductUpdated as well as ProductCreated, so a variant added to an
 * existing product gets its row too, and a consumer that missed an earlier event
 * catches up from the next one it sees.
 */
@Service
public class InventorySetupService {

    private static final Logger log = LoggerFactory.getLogger(InventorySetupService.class);
    private static final String DEFAULT_WAREHOUSE = "DEFAULT";

    private final InventoryRepository inventories;
    private final WarehouseRepository warehouses;

    public InventorySetupService(InventoryRepository inventories,
                                 WarehouseRepository warehouses) {
        this.inventories = inventories;
        this.warehouses = warehouses;
    }

    @Transactional
    public int ensureStockRows(ProductPayload product) {
        if (product.variants() == null || product.variants().isEmpty()) {
            return 0;
        }

        UUID warehouseId = warehouses.findByCode(DEFAULT_WAREHOUSE)
            .map(Warehouse::getId)
            .orElseThrow(() -> new IllegalStateException(
                "No DEFAULT warehouse — V2 seeds it, so this means the migration did not run"));

        int created = 0;
        for (VariantPayload variant : product.variants()) {
            if (variant.variantId() == null) {
                continue;
            }
            created += inventories.createIfAbsent(variant.variantId(), warehouseId);
        }

        if (created > 0) {
            log.info("Created {} stock row(s) for product {}", created, product.slug());
        }
        return created;
    }
}
