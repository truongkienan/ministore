-- The idempotency key was UNIQUE (reference_type, reference_id, type), which
-- allows exactly one RESERVE row per order. OrderCreated carries an items array,
-- so a multi-line order violates it on the second line.
--
-- Adding variant_id keeps the guarantee that matters — a replayed OrderCreated
-- cannot reserve the same variant twice — while allowing the several lines one
-- order actually has.
--
-- database-design.md, kafka-events.md and service-communication.md all state the
-- three-column form; all three are superseded by this.

ALTER TABLE inventory_transactions
DROP CONSTRAINT uq_inventory_transactions_reference;

ALTER TABLE inventory_transactions
    ADD CONSTRAINT uq_inventory_transactions_reference
        UNIQUE (reference_type, reference_id, type, variant_id);
