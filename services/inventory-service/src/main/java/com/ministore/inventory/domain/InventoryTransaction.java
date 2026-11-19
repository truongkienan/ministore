package com.ministore.inventory.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import org.hibernate.annotations.UuidGenerator;

import java.time.Instant;
import java.util.UUID;

/**
 * Append-only. No updated_at and no setters: a movement that happened cannot
 * later have happened differently, and a correction is a new ADJUST row.
 *
 * quantity is signed by the movement's effect on sellable stock — RESERVE is
 * negative because those units stopped being sellable, even though on_hand did
 * not change. SUM(quantity) is therefore not one meaningful total across types;
 * the ledger records two different quantities.
 */
@Entity
@Table(name = "inventory_transactions")
public class InventoryTransaction {

    @Id
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @Column(name = "variant_id", nullable = false)
    private UUID variantId;

    @Column(name = "warehouse_id", nullable = false)
    private UUID warehouseId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private TransactionType type;

    @Column(nullable = false)
    private int quantity;

    @Column(name = "reference_type", length = 30)
    private String referenceType;

    @Column(name = "reference_id", length = 100)
    private String referenceId;

    @Column(length = 255)
    private String note;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected InventoryTransaction() {
        // required by JPA
    }

    public InventoryTransaction(UUID variantId, UUID warehouseId, TransactionType type,
                                int quantity, String referenceType, String referenceId,
                                String note) {
        this.variantId = variantId;
        this.warehouseId = warehouseId;
        this.type = type;
        this.quantity = quantity;
        this.referenceType = referenceType;
        this.referenceId = referenceId;
        this.note = note;
    }

    @PrePersist
    void onCreate() {
        this.createdAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public UUID getVariantId() {
        return variantId;
    }

    public UUID getWarehouseId() {
        return warehouseId;
    }

    public TransactionType getType() {
        return type;
    }

    public int getQuantity() {
        return quantity;
    }

    /** Added by TASK-143: the movement history view reads it. */
    public String getReferenceType() {
        return referenceType;
    }

    /**
     * The reason a manual adjustment was made — TASK-143 is the first writer.
     *
     * The column has existed since V1 and nothing ever set it, so every row in
     * the log so far has a null note. That is correct for an automatic
     * movement: a reservation's reason is the order it names.
     */
    public String getNote() {
        return note;
    }

    public String getReferenceId() {
        return referenceId;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
