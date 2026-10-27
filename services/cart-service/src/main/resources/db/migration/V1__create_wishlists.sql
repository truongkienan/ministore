-- TASK-087. cart-service's first migration: the PostgreSQL half of a service
-- that has been running on Redis alone since TASK-082.
--
-- Carts are not here and never will be. Q-006 put them in Redis because they
-- are the highest-write data in the system and disposable; wishlists are
-- long-lived and must never expire, which is the opposite requirement and the
-- reason this service runs two connection pools.

CREATE TABLE wishlists (
                           id          UUID         PRIMARY KEY,
                           customer_id UUID         NOT NULL,
                           name        VARCHAR(100) NOT NULL DEFAULT 'My Wishlist',
                           created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
                           updated_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);

-- customer_id is a plain column with no foreign key: customers live in
-- customer-service's database, and a cross-service FK is forbidden. Validated
-- by the authenticated subject rather than by the database.
CREATE INDEX ix_wishlists_customer ON wishlists (customer_id);

-- TASK-087 exposes one implicit "My Wishlist" per customer, but the schema
-- supports named lists and this constraint is what keeps that true. Adding
-- named wishlists later needs new endpoints, not a migration.
CREATE UNIQUE INDEX ux_wishlists_customer_name ON wishlists (customer_id, name);

CREATE TABLE wishlist_items (
                                wishlist_id UUID        NOT NULL REFERENCES wishlists (id) ON DELETE CASCADE,
                                variant_id  UUID        NOT NULL,
                                created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),

    -- Composite, so a duplicate is impossible by construction rather than by a
    -- check someone could forget. The API answers an already-saved variant with
    -- a no-op: a wishlist is a SET, and "save this" asserted twice is the same
    -- assertion — unlike the cart's add, which sums because two presses are two
    -- intentions.
                                PRIMARY KEY (wishlist_id, variant_id)
);

-- "How many people saved this?" — the only query that reads by variant.
CREATE INDEX ix_wishlist_items_variant ON wishlist_items (variant_id);

-- No updated_at on wishlist_items. Documented exception in database-design.md:
-- an entry is added or removed, never edited.
