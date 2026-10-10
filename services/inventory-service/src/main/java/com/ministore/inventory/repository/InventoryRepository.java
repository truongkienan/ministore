package com.ministore.inventory.repository;

import com.ministore.inventory.domain.Inventory;
import com.ministore.inventory.domain.InventoryId;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface InventoryRepository extends JpaRepository<Inventory, InventoryId> {

    List<Inventory> findByVariantId(UUID variantId);

    /** Batched for the gRPC check: one query per cart, not one per line. */
    List<Inventory> findByVariantIdIn(Collection<UUID> variantIds);

    Page<Inventory> findAllByOrderByVariantIdAsc(Pageable pageable);

    /**
     * Low-stock view for the dashboard. The comparison is on available rather
     * than on hand, because stock already promised to an order is not stock you
     * can sell.
     */
    @Query("SELECT i FROM Inventory i "
        + "WHERE (i.quantityOnHand - i.quantityReserved) <= i.reorderLevel "
        + "ORDER BY (i.quantityOnHand - i.quantityReserved) ASC")
    Page<Inventory> findBelowReorderLevel(Pageable pageable);
}
