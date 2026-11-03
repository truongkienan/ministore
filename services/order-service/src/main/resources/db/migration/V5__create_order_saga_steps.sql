-- TASK-097 Stage A: the checkout saga's step record.
--
-- TASK-097's expected result asks for two things beyond the happy path —
-- "every step is recorded and replayable" — and neither is satisfied by what
-- already exists.
--
-- order_status_history records STATUS CHANGES, not steps. That is a different
-- set, and the gap is not hypothetical: a PAYPAL order's stock reservation
-- advances no status at all (it stays PENDING until payment settles, per the
-- PAID → CONFIRMED decision in Change Log v9.9), so the single most important
-- step in the saga would leave no trace anywhere. The outbox records what this
-- service PUBLISHED, never what it consumed.
--
-- This table is the saga's own log: one row per step, keyed to the event that
-- caused it, carrying when it actually happened rather than when we heard.

CREATE TABLE order_saga_steps (
    id              UUID         PRIMARY KEY,

    order_id        UUID         NOT NULL REFERENCES orders (id) ON DELETE CASCADE,

    -- The seven steps of docs/distributed-transactions.md, and the CHECK
    -- deliberately permits steps NOTHING WRITES YET.
    --
    -- TASK-090 learned this the expensive way in reverse: it took ck_orders_status
    -- from a list of six when the state machine needed eight, which would have
    -- meant a later migration whose only purpose was widening a constraint that
    -- should have been right. PAYMENT_RECORD and PAYMENT_CAPTURE belong to
    -- payment-service, which does not exist until Phase 10; NOTIFY belongs to
    -- notification-service, which does not exist either. Listing them now costs
    -- nothing and saves a migration that would carry no information.
    --
    -- STOCK_CHECK is absent on purpose, and that is not an oversight: step 1 is
    -- a gRPC call made BEFORE the order exists, so there is no order_id to hang
    -- it on. Its failure returns 409 to the customer and no order is created.
    step            VARCHAR(40)  NOT NULL,

    outcome         VARCHAR(20)  NOT NULL,

    -- Set for STOCK_RESERVE, null for every order-level step.
    --
    -- This column is what makes completion detectable. inventory-service's
    -- StockMovementExecutor reserves an order all-or-nothing but emits ONE
    -- InventoryReserved PER VARIANT, keyed by variantId so per-variant ordering
    -- holds on the topic — so an order's lines arrive on different partitions,
    -- concurrently, in any order. One event does not mean "this order's stock is
    -- held"; the saga must count distinct variants and compare.
    --
    -- No FK: product variants live in catalog-service.
    variant_id      UUID,

    -- The eventId of the Kafka event that caused this step, when one did.
    --
    -- UNIQUE but NULLABLE, the shape TASK-096 Stage B proved in
    -- internal-identity's audit_logs: the INSERT is the deduplication, with no
    -- existsBy pre-check to lose under concurrency, and NULL for steps this
    -- service takes on its own initiative — ORDER_CONFIRM has no source event.
    -- PostgreSQL permits many NULLs in a unique index, which is the whole reason
    -- this works.
    source_event_id UUID,

    -- The salient facts, not the whole envelope: quantity and warehouse for a
    -- reservation, requested/available/reason for a failure.
    --
    -- Maps rather than a pre-serialised string, which is the double-encoding
    -- defect Stage B hit — a JSON string in a JSONB column arrives escaped and
    -- no ->> can read into it.
    --
    -- Not the full payload. That is already on the topic, and copying it here
    -- would make this table a second, staler record of the same bytes.
    detail          JSONB,

    -- WHEN IT HAPPENED, taken from the event, not when we consumed it.
    --
    -- Both columns exist deliberately. Stage B's AuditLog stamped now()
    -- unconditionally and would have made every consumed row read as if the
    -- action occurred at catch-up time — a quiet falsification in a record whose
    -- purpose is answering "when". Keeping both makes consumer lag visible
    -- instead of hiding it.
    occurred_at     TIMESTAMPTZ  NOT NULL,

    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),

    CONSTRAINT ck_order_saga_steps_step CHECK (step IN (
        'STOCK_RESERVE',
        'PAYMENT_RECORD',
        'PAYMENT_CAPTURE',
        'ORDER_CONFIRM',
        'NOTIFY')),

    CONSTRAINT ck_order_saga_steps_outcome CHECK (outcome IN ('SUCCEEDED', 'FAILED'))
);

-- Idempotency. At-least-once delivery means a redelivery WILL happen, and this
-- is what makes the second one a no-op rather than a second step row inflating
-- the reserved-variant count and confirming an order whose stock is not held.
CREATE UNIQUE INDEX uq_order_saga_steps_source_event
    ON order_saga_steps (source_event_id);

-- The constraint that makes "count the distinct reserved variants" TRUSTWORTHY
-- rather than hopeful.
--
-- uq_..._source_event above stops the same EVENT being recorded twice. This
-- stops the same (order, step, variant) being recorded twice under two different
-- event ids, which that index cannot see. Without it the count is only as
-- correct as the producer's event-id discipline.
--
-- NULLS NOT DISTINCT is the load-bearing part, and PostgreSQL 15+ only. By
-- default a unique index treats every NULL as distinct, so ORDER_CONFIRM —
-- which has a null variant_id — could be recorded any number of times. Here two
-- nulls collide, so each order-level step is recorded exactly once too.
CREATE UNIQUE INDEX uq_order_saga_steps_order_step_variant
    ON order_saga_steps (order_id, step, variant_id) NULLS NOT DISTINCT;

-- The completion query: how many distinct variants of this order are reserved?
-- Also serves "show me this order's saga" on the dashboard.
CREATE INDEX idx_order_saga_steps_order ON order_saga_steps (order_id, step);

COMMENT ON TABLE order_saga_steps IS
    'One row per checkout-saga step. Append-only; the saga never rewrites a step.';

COMMENT ON COLUMN order_saga_steps.variant_id IS
    'Set for STOCK_RESERVE only — inventory-service emits one event per variant.';

COMMENT ON COLUMN order_saga_steps.occurred_at IS
    'When the step happened, from the source event. created_at is when we recorded it.';
