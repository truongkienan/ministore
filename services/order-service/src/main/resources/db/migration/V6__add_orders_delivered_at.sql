-- TASK-207: record WHEN an order was delivered, so the state machine can tell
-- PAID-after-PENDING from PAID-after-DELIVERED.
--
-- WHY A COLUMN RATHER THAN A QUERY. The only existing record that an order was
-- ever delivered is a row in order_status_history, and OrderTransition is a
-- pure table with no database access — reading history from it would make the
-- lifecycle rules depend on a repository. `orders.placed_at` already
-- denormalises a lifecycle moment onto the order for the same reason, so this
-- follows a shape the schema has rather than introducing one.
--
-- WHY NOT A NINTH STATUS. The alternative was a COMPLETED or SETTLED status for
-- "paid after delivery", which would mean altering ck_orders_status, the two
-- CHECK constraints on order_status_history, the client's ORDER_STATUSES list
-- and the dashboard's button rendering — a great deal of surface for one edge,
-- and it would change what every existing order's status MEANS.
--
-- NULLABLE AND BACKFILLED, and the backfill is the interesting half. Orders
-- already in the table may have passed through DELIVERED before this column
-- existed, and order_status_history is exactly the append-only log that knows.
-- Without the backfill an order delivered yesterday would still be cancellable
-- today, which is the defect this migration exists to close.

ALTER TABLE orders
    ADD COLUMN delivered_at TIMESTAMPTZ NULL;

COMMENT ON COLUMN orders.delivered_at IS
    'When the order reached DELIVERED, or NULL if it never has. Set once and '
    'never cleared: it records that delivery happened, not the current status. '
    'TASK-207 — PAID is terminal only for an order that has been delivered.';

-- Backfill from the append-only history. MIN rather than MAX: if an order
-- somehow reached DELIVERED more than once, the first arrival is the one that
-- makes it undeliverable-again, and taking the latest would be the wrong answer
-- for the same reason a re-entry should not reopen cancellation.
UPDATE orders o
SET delivered_at = h.first_delivered
FROM (
    SELECT order_id, MIN(created_at) AS first_delivered
    FROM order_status_history
    WHERE to_status = 'DELIVERED'
    GROUP BY order_id
) h
WHERE o.id = h.order_id
  AND o.delivered_at IS NULL;

-- An order whose CURRENT status is DELIVERED must have the marker even if its
-- history is incomplete — the status itself is proof, and a missing history row
-- must not leave the hole open.
UPDATE orders
SET delivered_at = COALESCE(delivered_at, updated_at)
WHERE status = 'DELIVERED'
  AND delivered_at IS NULL;

-- Partial, because only delivered orders are ever looked up by it and they are
-- the minority. The dashboard's allowed-transitions read is per-order by
-- primary key, so this exists for reporting rather than for that path.
CREATE INDEX idx_orders_delivered_at
    ON orders (delivered_at)
    WHERE delivered_at IS NOT NULL;
