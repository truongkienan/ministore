-- TASK-096 Stage A: one field cannot serve two audiences.
--
-- order_status_history.reason has held a single value since TASK-090, and
-- TASK-095 exposes it VERBATIM on the customer tracking timeline. That was the
-- right call for the customer — it is the only explanation they get for a
-- cancellation, and suppressing it would leave a staff cancellation
-- unexplained — but it means whatever an internal user types into TASK-096's
-- dashboard is published.
--
-- TASK-096's description does not mention that, and a dashboard author would
-- reasonably assume a field called "reason" on an internal endpoint is
-- internal. One field serving both audiences is how a staff note about a
-- customer ends up on that customer's tracking page.
--
-- So the two audiences get two columns.

ALTER TABLE order_status_history
    ADD COLUMN internal_note VARCHAR(500);

COMMENT ON COLUMN order_status_history.reason IS
    'Customer-facing. Published verbatim on the tracking timeline (TASK-095).';

COMMENT ON COLUMN order_status_history.internal_note IS
    'Staff-only. Never exposed on any customer-facing endpoint. Audited.';

-- `reason` KEEPS its name and its meaning rather than being renamed to
-- customer_reason, which was the alternative.
--
-- Renaming would have been clearer in isolation and wrong in practice: TASK-095
-- already ships `reason` in the tracking response, so a rename would either
-- break that published field name or require the API to keep saying `reason`
-- while the column said something else — a mismatch that outlives whoever
-- remembers why.
--
-- The new column is the one with no consumers yet, so it is the one that gets
-- the explicit name.

-- Nullable, and longer than `reason`'s 255.
--
-- Nullable because most transitions have no staff note at all: the saga and the
-- payment consumer write none, and requiring one would mean inventing text for
-- a machine. 500 because an internal note is where someone explains a refund
-- decision or a customer's phone call, which does not fit in a sentence —
-- whereas `reason` stays at 255 precisely because it is published and should
-- stay short.

-- No index. The only reads are by order_id, which
-- idx_order_status_history_order already covers; nobody searches note text, and
-- a full-text index on a column with no search requirement is a cost with no
-- consumer.
