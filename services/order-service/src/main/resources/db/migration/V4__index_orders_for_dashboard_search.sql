-- TASK-096 Stage C: indexes for searching orders ACROSS customers.
--
-- Every index on `orders` so far was built for a customer looking at their own
-- orders. idx_orders_customer_placed leads with customer_id, so a dashboard
-- query that does not know the customer cannot use it at all. The two queries
-- below would have been sequential scans over every order in the system,
-- getting slower for the life of the shop.

-- "Find this customer's orders, I have their email."
--
-- lower(), because customer_email is a SNAPSHOT taken at checkout and nothing
-- normalises its case — the same person may appear as Alice@example.com on one
-- order and alice@example.com on another. A plain index on customer_email would
-- be unusable for a case-insensitive search, and support staff type what the
-- customer told them on the phone.
--
-- This serves exact match AND PREFIX match (LIKE 'alice@%'), but only because
-- of text_pattern_ops, which is not decoration. These databases are en_US.utf8,
-- and a default btree orders by LOCALE collation — which does not match the
-- byte-prefix semantics LIKE needs, so PostgreSQL cannot turn 'alice@%' into a
-- range and falls back to a sequential scan. Proven rather than assumed: with
-- the plain opclass and enable_seqscan = off, the planner STILL refused the
-- index, so it is a capability limit and not a cost preference.
--
-- text_pattern_ops orders by byte, which lets the planner rewrite
-- LIKE 'alice@%' into (~>=~ 'alice@' AND ~<~ 'alice A'). One index serves both
-- that and plain equality, so no second index is needed.
--
-- What it gives up is locale-correct ORDER BY and range comparison on this
-- expression. Nothing asks for either.
--
-- A contains-search (LIKE '%@example.com') cannot use a btree under ANY opclass
-- and would need pg_trgm; deliberately not added, because no requirement asks
-- for it and an unused extension is a dependency with no consumer.
CREATE INDEX idx_orders_customer_email
    ON orders (lower(customer_email) text_pattern_ops);

-- The default dashboard listing: every order, newest first.
--
-- DESC to match the query's ORDER BY. PostgreSQL can scan a btree backwards, so
-- an ASC index would also work — DESC is declared because it states the intent
-- the dashboard actually has, and a reader comparing the two sees them agree.
CREATE INDEX idx_orders_placed_at ON orders (placed_at DESC);

-- No index on (status, placed_at DESC), and that is a judgement rather than an
-- omission. idx_orders_status already exists from V1, and `status` has eight
-- values — so filtering by it leaves roughly an eighth of the table, which
-- PostgreSQL will sort cheaply. A composite would help only once one status
-- holds most of the rows, which is a reason to add it then with the evidence,
-- not now on a guess.
--
-- No index on order_number either: its UNIQUE constraint already builds one,
-- and that serves both exact lookup and prefix search.
