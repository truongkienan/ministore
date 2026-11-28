-- TASK-205: the staff customer listing needs to search by email and by name.
--
-- V1 ALREADY ANTICIPATED THIS AND INDEXED THE WRONG HALF. Its comment on the
-- email column reads "A replica for display and dashboard search", and the only
-- index it created was `idx_customers_phone` — "database-design.md specifies
-- this for dashboard customer lookup by phone". So phone lookup has had an index
-- since Phase 7 and the search the same comment describes has had none.
--
-- Nothing was wrong until now: there was no listing endpoint, so there was no
-- query to be slow. This adds the indexes alongside the endpoint that uses them.

-- THE SAME SHAPE order-service's V4 USES, and for the same reasons, which are
-- worth repeating because getting either half wrong leaves a sequential scan
-- that looks perfectly healthy on a development database with four rows:
--
--   * lower(...) in the index EXPRESSION, because the search is
--     case-insensitive and a btree on the raw column cannot serve a predicate
--     that says lower(email). The predicate must spell the expression
--     identically — InternalCustomerService does.
--
--   * text_pattern_ops, because the default collation's operator class does not
--     support LIKE 'prefix%' unless the database was initialised with the C
--     locale. Without it the index exists, is never used, and no error is
--     raised anywhere.
--
-- A CONTAINS-SEARCH ('%@example.com') CANNOT USE A BTREE under any opclass and
-- would need pg_trgm. Deliberately not added, the same call V4 made: no
-- requirement asks for it, and an unused extension is a dependency with no
-- consumer. The endpoint therefore matches a PREFIX, and says so.
CREATE INDEX idx_customers_email_lower
    ON customers (lower(email) text_pattern_ops);

-- Names are searched the same way. A shopper is as likely to be found by name
-- as by email when a support agent has only what the caller said out loud.
CREATE INDEX idx_customers_full_name_lower
    ON customers (lower(full_name) text_pattern_ops);

-- The default listing: every customer, newest profile first.
--
-- DESC to match the ORDER BY exactly. A btree can be read backwards, so an ASC
-- index would serve this too — but the declared direction is documentation of
-- which way the table is normally read, and it costs nothing.
CREATE INDEX idx_customers_created_at ON customers (created_at DESC);

COMMENT ON INDEX idx_customers_email_lower IS
    'TASK-205 — case-insensitive PREFIX search from the dashboard. The '
    'predicate must say lower(email) LIKE ... or this index is not used.';
