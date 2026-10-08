-- Diacritic-insensitive search. Vietnamese shoppers routinely type without tone
-- marks, so "ca rot" must find "Cà rốt". Without this, search silently returns
-- nothing for most real queries against a Vietnamese catalogue.

CREATE EXTENSION IF NOT EXISTS unaccent;

-- Both unaccent overloads are STABLE, not IMMUTABLE, because a dictionary can in
-- principle be redefined — and a generated column requires IMMUTABLE. This
-- wrapper asserts what PostgreSQL will not assume. The standard workaround, with
-- one consequence worth knowing: if unaccent.rules is ever edited, every stored
-- search_vector is stale and this column must be regenerated.
CREATE OR REPLACE FUNCTION immutable_unaccent(text)
RETURNS text
LANGUAGE sql
IMMUTABLE
PARALLEL SAFE
STRICT
AS $$ SELECT public.unaccent('public.unaccent'::regdictionary, $1) $$;

-- A generated column's expression cannot be altered in place, only dropped and
-- recreated. Dropping the column drops its index with it; both come back below.
-- Existing rows are recomputed automatically when the column is added.
ALTER TABLE products DROP COLUMN search_vector;

ALTER TABLE products ADD COLUMN search_vector TSVECTOR
    GENERATED ALWAYS AS (
        to_tsvector('simple',
                    immutable_unaccent(coalesce(name, '') || ' ' || coalesce(description, '')))
        ) STORED;

CREATE INDEX idx_products_search ON products USING GIN (search_vector);
