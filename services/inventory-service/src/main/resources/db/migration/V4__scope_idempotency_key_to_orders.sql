-- TASK-143. The idempotency key is scoped to order movements, which is the only
-- thing it was ever built to protect.
--
-- V1 created UNIQUE (reference_type, reference_id, type) to stop a replayed
-- OrderCreated reserving twice, and V3 widened it with variant_id so a
-- multi-line order could reserve each line. Both forms assume the reference
-- identifies an EVENT that must be applied at most once.
--
-- A MANUAL ADJUSTMENT HAS NO SUCH REFERENCE, and deduplicating one is wrong.
-- TASK-143 records a receipt as (MANUAL, <acting user id>, RECEIPT, variant) —
-- so a second delivery of the same variant received by the same person
-- violated the constraint, and the second receipt of the day was refused as a
-- CONSTRAINT_VIOLATION. Receiving stock twice is not a replay; it is Tuesday.
--
-- Making the index PARTIAL keeps the order guarantee exactly as it is while
-- letting manual movements accumulate. The alternative considered was giving
-- each adjustment a synthetic unique reference, which would have satisfied the
-- constraint and left reference_id meaningless — it would no longer say what
-- caused the movement, which is the column's whole purpose.
--
-- A UNIQUE INDEX rather than a UNIQUE CONSTRAINT, because a constraint takes no
-- WHERE clause. Same reasoning as the partial indexes in catalog-service's V2.
--
-- Order idempotency is untouched: TASK-074's concurrency tests cover it, and
-- they exercise ORDER rows only.

ALTER TABLE inventory_transactions
    DROP CONSTRAINT uq_inventory_transactions_reference;

CREATE UNIQUE INDEX uq_inventory_transactions_reference
    ON inventory_transactions (reference_type, reference_id, type, variant_id)
    WHERE reference_type = 'ORDER';
