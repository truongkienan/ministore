package com.ministore.inventory.repository;

import com.ministore.inventory.domain.Inventory;
import com.ministore.inventory.domain.InventoryId;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.repository.query.Param;
import org.springframework.data.jpa.repository.Modifying;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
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

    /**
     * SELECT ... FOR UPDATE. Contenders queue on the row rather than colliding on
     * the version, so each reads state that is already settled and decides once.
     *
     * @Version stays on the entity and still increments — it protects any path
     * that does not take this lock. But optimistic locking alone is the wrong
     * tool for a single hot row: twenty threads reserving the same variant lose
     * the race repeatedly and exhaust their retries, which surfaced as 500s
     * where INSUFFICIENT_STOCK was the right answer.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT i FROM Inventory i WHERE i.variantId = :variantId")
    List<Inventory> lockByVariantId(@Param("variantId") UUID variantId);

    /**
     * The close path knows its warehouse: the RESERVE row recorded it. Releasing
     * to the warehouse the hold was taken from is the correct behaviour even
     * with several warehouses, which is why this exists alongside
     * lockByVariantId's findFirst() — that one still guesses.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT i FROM Inventory i WHERE i.variantId = :variantId AND i.warehouseId = :warehouseId")
    Optional<Inventory> lockByVariantAndWarehouse(@Param("variantId") UUID variantId,
                                                  @Param("warehouseId") UUID warehouseId);

    /**
     * ON CONFLICT DO NOTHING rather than catching a duplicate-key violation.
     * TASK-074 showed why: a constraint violation marks the transaction
     * rollback-only, so the commit throws even if the exception is caught. Not
     * causing the violation beats handling it.
     *
     * This is the idempotency kafka-events.md names for this consumer — the
     * composite key means a redelivered ProductCreated changes nothing.
     */
    @Modifying
    @Query(value = """
        INSERT INTO inventories (variant_id, warehouse_id)
        VALUES (:variantId, :warehouseId)
        ON CONFLICT (variant_id, warehouse_id) DO NOTHING
        """, nativeQuery = true)
    int createIfAbsent(@Param("variantId") UUID variantId,
                       @Param("warehouseId") UUID warehouseId);
}
