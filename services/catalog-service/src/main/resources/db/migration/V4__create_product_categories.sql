-- Many-to-many between products and categories.
--
-- No updated_at. The Conventions section requires created_at and updated_at on every table
-- "unless a table documents an explicit exception" — this is that exception, and the first one
-- in the project. A join row is inserted or deleted, never modified; it has no field that
-- could change.
--
-- The two foreign keys are deliberately asymmetric:
--   product_id  CASCADE  — deleting a product removes its category assignments, because an
--                          assignment is part of the product, not a thing of its own
--   category_id RESTRICT — deleting a category that still has products is refused, because a
--                          category is a structure someone must empty first
-- This asymmetry is what gives TASK-063's delete endpoint something to enforce.

CREATE TABLE product_categories (
                                    product_id  UUID        NOT NULL REFERENCES products (id)   ON DELETE CASCADE,
                                    category_id UUID        NOT NULL REFERENCES categories (id) ON DELETE RESTRICT,
                                    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
                                    CONSTRAINT pk_product_categories PRIMARY KEY (product_id, category_id)
);

-- One index, not two. The composite primary key's btree already answers "categories of this
-- product" because product_id is its leading column. Only the reverse direction needs its own
-- index: "products in this category", which is the shop page query.
CREATE INDEX idx_product_categories_category ON product_categories (category_id);
