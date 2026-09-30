-- Product core. Every product has at least one variant: sku, price and currency live on the
-- variant, never on the product. A simple grocery item gets one default variant. That costs a
-- few rows and removes every "does this product have variants?" branch from cart, order and
-- inventory code.
--
-- Table order matters. Each FK needs its target to exist already:
--   units -> products -> product_variants -> product_images

CREATE TABLE units (
                       code       VARCHAR(10) PRIMARY KEY,
                       name       VARCHAR(50) NOT NULL,
                       created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
                       updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);


-- search_vector is GENERATED STORED, so PostgreSQL recomputes it on every write and no
-- application code can forget to. The config name must be spelled out: to_tsvector(text) is
-- only STABLE because it reads default_text_search_config, and a generated column requires
-- IMMUTABLE. 'simple' rather than 'english' — English stemming would drop Vietnamese syllables
-- that happen to be English stopwords. TASK-066 revisits this with real data.
--
-- coalesce is required: description is nullable, and NULL || anything is NULL, which would
-- leave the whole vector empty for every product without a description.

CREATE TABLE products (
                          id             UUID         PRIMARY KEY,
                          name           VARCHAR(200) NOT NULL,
                          slug           VARCHAR(220) NOT NULL UNIQUE,
                          description    TEXT,
                          unit_code      VARCHAR(10)  NOT NULL REFERENCES units (code),
                          status         VARCHAR(20)  NOT NULL DEFAULT 'DRAFT',
                          search_vector  TSVECTOR     GENERATED ALWAYS AS (
                              to_tsvector('simple',
                                          coalesce(name, '') || ' ' || coalesce(description, ''))
                              ) STORED,
                          average_rating NUMERIC(2,1) NOT NULL DEFAULT 0.0,
                          review_count   INT          NOT NULL DEFAULT 0,
                          created_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
                          updated_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
                          CONSTRAINT ck_products_status CHECK (status IN ('DRAFT', 'ACTIVE', 'ARCHIVED'))
);

CREATE INDEX idx_products_status ON products (status);
CREATE INDEX idx_products_search ON products USING GIN (search_vector);


-- product_id CASCADEs: a variant is part of its product, not a structure with its own life.
-- This is the deliberate opposite of categories.parent_id, which refuses the delete.
--
-- All variants of one product must share a currency. No single-table constraint can express
-- that, so catalog-service enforces it on write per database-design.md:599.

CREATE TABLE product_variants (
                                  id               UUID          PRIMARY KEY,
                                  product_id       UUID          NOT NULL REFERENCES products (id) ON DELETE CASCADE,
                                  sku              VARCHAR(64)   NOT NULL UNIQUE,
                                  name             VARCHAR(150),
                                  price            NUMERIC(19,4) NOT NULL,
                                  currency         CHAR(3)       NOT NULL,
                                  compare_at_price NUMERIC(19,4),
                                  attributes       JSONB         NOT NULL DEFAULT '{}'::jsonb,
                                  is_default       BOOLEAN       NOT NULL DEFAULT false,
                                  created_at       TIMESTAMPTZ   NOT NULL DEFAULT now(),
                                  updated_at       TIMESTAMPTZ   NOT NULL DEFAULT now(),
                                  CONSTRAINT ck_product_variants_price CHECK (price >= 0),
                                  CONSTRAINT ck_product_variants_compare_at
                                      CHECK (compare_at_price IS NULL OR compare_at_price >= price)
);

CREATE INDEX idx_product_variants_product ON product_variants (product_id);
CREATE INDEX idx_product_variants_currency ON product_variants (currency);
CREATE INDEX idx_product_variants_attributes ON product_variants USING GIN (attributes);

-- Partial UNIQUE: exactly one default variant per product. This cannot be written as a table
-- constraint — UNIQUE constraints take no WHERE clause. It has to be a CREATE UNIQUE INDEX.
CREATE UNIQUE INDEX uq_product_variants_one_default
    ON product_variants (product_id) WHERE is_default;


-- variant_id is nullable: an image belongs to the product, and optionally depicts one variant.
-- It CASCADEs because a photo of a variant means nothing once the variant is gone.

CREATE TABLE product_images (
                                id            UUID         PRIMARY KEY,
                                product_id    UUID         NOT NULL REFERENCES products (id) ON DELETE CASCADE,
                                variant_id    UUID         REFERENCES product_variants (id) ON DELETE CASCADE,
                                url           VARCHAR(500) NOT NULL,
                                alt_text      VARCHAR(255),
                                display_order INT          NOT NULL DEFAULT 0,
                                is_primary    BOOLEAN      NOT NULL DEFAULT false,
                                created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
                                updated_at    TIMESTAMPTZ  NOT NULL DEFAULT now()
);

-- Composite, not two indexes: the gallery query is "images for this product, in order".
CREATE INDEX idx_product_images_product ON product_images (product_id, display_order);

CREATE UNIQUE INDEX uq_product_images_one_primary
    ON product_images (product_id) WHERE is_primary;
