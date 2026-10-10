package com.ministore.inventory.repository;

import com.ministore.inventory.domain.InventoryTransaction;
import com.ministore.inventory.domain.TransactionType;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface InventoryTransactionRepository
    extends JpaRepository<InventoryTransaction, UUID> {

    /**
     * The idempotency pre-check. The UNIQUE constraint is the real guarantee —
     * this only avoids doing the work before hitting it, and two callers racing
     * will still both pass here, which is why the constraint matters.
     */
    boolean existsByReferenceTypeAndReferenceIdAndType(
        String referenceType, String referenceId, TransactionType type);

    List<InventoryTransaction> findByReferenceTypeAndReferenceIdOrderByCreatedAtAsc(
        String referenceType, String referenceId);
}
