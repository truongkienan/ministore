-- Stock per variant per warehouse. One DEFAULT warehouse is seeded by V2, so no
-- allocation logic is needed today — and because the key is already composite,
-- adding a second location later needs no primary-key migration.

CREATE TABLE warehouses (
                            id           UUID         PRIMARY KEY,
                            code         VARCHAR(20)  NOT NULL UNIQUE,
                            name         VARCHAR(100) NOT NULL,
                            address_line VARCHAR(255),
    -- Cross-service: address-service owns wards, so no foreign key. Validated by
    -- calling that service on write, never by the database.
                            ward_code    INT,
                            is_active    BOOLEAN      NOT NULL DEFAULT true,
                            created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
                            updated_at   TIMESTAMPTZ  NOT NULL DEFAULT now()
);


-- variant_id has NO foreign key. catalog-service owns variants, and inventory
-- learns about new ones from a ProductCreated event — the same cross-service rule
-- that stops customer_addresses referencing wards.
--
-- The composite primary key is the idempotency guard kafka-events.md names: a
-- replayed ProductCreated cannot create a second stock row for the same variant,
-- because the insert violates the key.

CREATE TABLE inventories (
                             variant_id        UUID        NOT NULL,
                             warehouse_id      UUID        NOT NULL REFERENCES warehouses (id),
                             quantity_on_hand  INT         NOT NULL DEFAULT 0,
                             quantity_reserved INT         NOT NULL DEFAULT 0,
                             reorder_level     INT         NOT NULL DEFAULT 0,
    -- Optimistic locking. Two concurrent reservations for the last unit must not
    -- both succeed; the version check makes the loser retry rather than oversell.
                             version           BIGINT      NOT NULL DEFAULT 0,
                             created_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
                             updated_at        TIMESTAMPTZ NOT NULL DEFAULT now(),

                             CONSTRAINT pk_inventories PRIMARY KEY (variant_id, warehouse_id),
                             CONSTRAINT ck_inventories_on_hand_not_negative  CHECK (quantity_on_hand >= 0),
                             CONSTRAINT ck_inventories_reserved_not_negative CHECK (quantity_reserved >= 0),
    -- Available = on_hand - reserved, computed on read and never stored. This
    -- CHECK is what keeps that subtraction from ever going negative.
                             CONSTRAINT ck_inventories_reserved_within_stock CHECK (quantity_reserved <= quantity_on_hand)
);

CREATE INDEX idx_inventories_warehouse ON inventories (warehouse_id);


-- Append-only movement log. No updated_at — the second documented exception to
-- the standard-columns convention, after product_categories. A movement that
-- happened cannot later have happened differently; a correction is a new ADJUST
-- row, not an edit.

CREATE TABLE inventory_transactions (
                                        id             UUID         PRIMARY KEY,
                                        variant_id     UUID         NOT NULL,
                                        warehouse_id   UUID         NOT NULL REFERENCES warehouses (id),
                                        type           VARCHAR(20)  NOT NULL,
    -- Signed: +50 for a receipt, -2 for a shipment. One column rather than
    -- separate in and out, so the running total is a plain SUM.
                                        quantity       INT          NOT NULL,
                                        reference_type VARCHAR(30),
                                        reference_id   VARCHAR(100),
                                        note           VARCHAR(255),
                                        created_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),

                                        CONSTRAINT ck_inventory_transactions_type
                                            CHECK (type IN ('RECEIPT', 'RESERVE', 'RELEASE', 'SHIP', 'ADJUST')),

    -- The second idempotency guard from kafka-events.md: a replayed OrderCreated
    -- cannot reserve the same order's stock twice.
    --
    -- reference_type and reference_id are nullable on purpose, and PostgreSQL
    -- treats NULLs as DISTINCT in a unique constraint — so any number of RECEIPT
    -- or ADJUST rows with no reference coexist happily, while two RESERVE rows
    -- for the same order collide. That is exactly the behaviour wanted, and it
    -- would break if the columns were made NOT NULL.
                                        CONSTRAINT uq_inventory_transactions_reference
                                            UNIQUE (reference_type, reference_id, type)
);

CREATE INDEX idx_inventory_transactions_variant
    ON inventory_transactions (variant_id, created_at DESC);


-- inventory-service's own outbox, created here rather than bolted on by TASK-076.
-- database-design.md assigns this service four tables, and catalog's outbox
-- arriving separately is why it needed a V7 afterwards to add correlation_id.
-- That column is present from the start here.

CREATE TABLE outbox_events (
                               id             UUID         PRIMARY KEY,
                               aggregate_type VARCHAR(50)  NOT NULL,
                               aggregate_id   UUID         NOT NULL,
                               event_type     VARCHAR(100) NOT NULL,
                               payload        JSONB        NOT NULL,
                               correlation_id VARCHAR(64),
                               created_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
                               published_at   TIMESTAMPTZ
);

CREATE INDEX idx_outbox_events_unpublished
    ON outbox_events (created_at)
    WHERE published_at IS NULL;
