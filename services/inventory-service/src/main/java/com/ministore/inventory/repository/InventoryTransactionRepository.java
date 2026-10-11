package com.ministore.inventory.repository;

import com.ministore.inventory.domain.InventoryTransaction;
import com.ministore.inventory.domain.TransactionType;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface InventoryTransactionRepository
    extends JpaRepository<InventoryTransaction, UUID> {

    /**
     * The idempotency pre-check, matching the widened UNIQUE constraint from V3.
     *
     * The variant is part of the key because an order has many lines: the
     * three-column form reported ALREADY_APPLIED for the second variant on the
     * same order and silently skipped its reservation. The concurrency tests in
     * TASK-074 missed it because every thread used a distinct order id.
     *
     * Still only a pre-check. Two callers racing both pass it, which is why the
     * constraint itself remains the guarantee.
     */
    boolean existsByReferenceTypeAndReferenceIdAndTypeAndVariantId(
        String referenceType, String referenceId, TransactionType type, UUID variantId);

    List<InventoryTransaction> findByReferenceTypeAndReferenceIdOrderByCreatedAtAsc(
        String referenceType, String referenceId);
}
