package com.ministore.inventory.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.Instant;
import java.util.UUID;

/**
 * Stock for one variant in one warehouse.
 *
 * variantId carries no association and no foreign key: catalog-service owns
 * variants and inventory learns of them from ProductCreated.
 *
 * available() is computed, never stored. Three numbers that can disagree is one
 * number too many, and ck_inventories_reserved_within_stock is what guarantees
 * the subtraction never goes negative.
 *
 * @Version maps the column TASK-074 relies on: two concurrent reservations for
 * the last unit must not both succeed, and optimistic locking makes the loser
 * retry rather than oversell.
 */
@Entity
@Table(name = "inventories")
@IdClass(InventoryId.class)
public class Inventory {

    @Id
    @Column(name = "variant_id", nullable = false)
    private UUID variantId;

    @Id
    @Column(name = "warehouse_id", nullable = false)
    private UUID warehouseId;

    @Column(name = "quantity_on_hand", nullable = false)
    private int quantityOnHand;

    @Column(name = "quantity_reserved", nullable = false)
    private int quantityReserved;

    @Column(name = "reorder_level", nullable = false)
    private int reorderLevel;

    @Version
    @Column(nullable = false)
    private long version;

    @Column(name = "created_at", nullable = false, insertable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false, insertable = false, updatable = false)
    private Instant updatedAt;

    protected Inventory() {
        // required by JPA
    }

    /** Derived on every read. Never a column. */
    public int available() {
        return quantityOnHand - quantityReserved;
    }

    public boolean belowReorderLevel() {
        return available() <= reorderLevel;
    }

    /**
     * Hold stock for an order. on_hand is untouched — the units still exist, they
     * are simply no longer sellable. ck_inventories_reserved_within_stock is the
     * backstop if this check is ever bypassed.
     */
    public void reserve(int quantity) {
        this.quantityReserved += quantity;
    }

    /** Cancellation or payment failure: the hold goes away, the stock stays. */
    public void release(int quantity) {
        this.quantityReserved -= quantity;
    }

    /** The order shipped. Both drop, so availability is unchanged by this step. */
    public void ship(int quantity) {
        this.quantityOnHand -= quantity;
        this.quantityReserved -= quantity;
    }

    public boolean canReserve(int quantity) {
        return available() >= quantity;
    }

    public UUID getVariantId() {
        return variantId;
    }

    public UUID getWarehouseId() {
        return warehouseId;
    }

    public int getQuantityOnHand() {
        return quantityOnHand;
    }

    public int getQuantityReserved() {
        return quantityReserved;
    }

    public int getReorderLevel() {
        return reorderLevel;
    }

    public long getVersion() {
        return version;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
