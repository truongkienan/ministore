-- TASK-092 adds a column TASK-090's schema does not have, and which TASK-092's
-- own description does not ask for.
--
-- The task's expected result is "one committed order produces exactly one
-- OrderCreated event". The outbox gives that half: one row, one publish. What
-- nothing gave is one SUBMIT producing one ORDER. Two POSTs — a double-click, or
-- a client retrying after a timeout it could not distinguish from a failure —
-- produced two orders, two order numbers, two events, and two stock
-- reservations in inventory.
--
-- NOT NULL is free right now and will not be again: orders holds zero rows. An
-- idempotency key a client may omit is one a client will omit, which is the same
-- reasoning that made checkout's expectedPrices required.

ALTER TABLE orders
    ADD COLUMN idempotency_key VARCHAR(64) NOT NULL;

-- Scoped to the CUSTOMER, not globally unique.
--
-- The value is client-supplied, so two customers presenting the same string is
-- not a thing to rule out by assuming they generate UUIDs. A global unique index
-- would let one customer's key collide with another's and reject a legitimate
-- order; scoping costs nothing and removes the possibility.
--
-- A plain index, not a constraint, for the same reason the project's other
-- uniqueness rules are indexes: it is the thing the race relies on.
CREATE UNIQUE INDEX uq_orders_customer_idempotency
    ON orders (customer_id, idempotency_key);

-- The index is the CHECK, not a lookup done before inserting.
--
-- Two concurrent submits with one key both read "no such key", both proceed, and
-- one fails on the index as a 500. That is the same defect SELECT MAX(...) + 1
-- would have had for order_number: a read-then-write that looks correct and
-- loses under concurrency. OrderCreationService therefore attempts the insert,
-- catches the integrity violation, and re-reads the order that won — letting the
-- database arbitrate instead of asking it a question whose answer expires.
