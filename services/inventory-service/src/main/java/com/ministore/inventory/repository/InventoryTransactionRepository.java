package com.ministore.inventory.repository;

import com.ministore.inventory.domain.InventoryTransaction;
import com.ministore.inventory.domain.TransactionType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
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

    /**
     * The movement history, newest first — TASK-143.
     *
     * THE FIRST READ OF THIS TABLE THAT IS NOT AN IDEMPOTENCY CHECK. Rows have
     * accumulated since TASK-073 and the only queries were the pre-check above
     * and a per-order lookup used internally, so nothing could show the
     * history the table had been keeping.
     *
     * DESCENDING, because a movement log is read from the most recent change.
     * Ties are broken by id so paging is stable: two movements written in the
     * same instant — which an order with several lines produces — would
     * otherwise be free to swap between pages, and a row could appear twice or
     * not at all.
     */
    Page<InventoryTransaction> findAllByOrderByCreatedAtDescIdDesc(Pageable pageable);

    /** The same, for one variant. */
    Page<InventoryTransaction> findByVariantIdOrderByCreatedAtDescIdDesc(
        UUID variantId, Pageable pageable);
}
