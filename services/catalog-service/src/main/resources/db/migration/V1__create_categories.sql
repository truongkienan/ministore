-- Category tree. Self-referencing parent_id, unbounded depth.
--
-- parent_id has no ON DELETE clause, so it defaults to NO ACTION: deleting a
-- category with children is refused. This is deliberately unlike
-- product_variants.product_id, which cascades — a product's variants are parts of
-- it, whereas a subtree is a structure someone must decide the fate of.
--
-- Cycle prevention beyond self-parenting lives in TASK-063's API. A longer cycle
-- (A -> B -> A) needs a recursive walk, which a CHECK constraint cannot express.

CREATE TABLE categories (
                            id            UUID         PRIMARY KEY,
                            parent_id     UUID         REFERENCES categories (id),
                            name          VARCHAR(100) NOT NULL,
                            slug          VARCHAR(120) NOT NULL UNIQUE,
                            description   TEXT,
                            display_order INT          NOT NULL DEFAULT 0,
                            is_active     BOOLEAN      NOT NULL DEFAULT true,
                            created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
                            updated_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
                            CONSTRAINT ck_categories_not_own_parent CHECK (parent_id IS NULL OR parent_id <> id)
);

CREATE INDEX idx_categories_parent ON categories (parent_id);
