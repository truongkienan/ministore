-- =============================================================================
--  payment-service schema — TASK-102
-- =============================================================================
--
-- Transcribed from docs/database-design.md's "Schema — payment-service" section,
-- which specifies every column, type, constraint and index. Nothing here is
-- invented; where this file departs from a project-wide convention it is because
-- that document says to, and the reason is repeated at the point of departure.
--
-- Its opening line is the premise for all of it: "Money is the one place where
-- eventual consistency is not acceptable. Every table here is PostgreSQL, every
-- amount is NUMERIC(19,4), and nothing is ever deleted."
-- =============================================================================


-- -----------------------------------------------------------------------------
--  payment_methods — what the store accepts, NOT what a customer has saved.
-- -----------------------------------------------------------------------------
-- Per-customer methods would mean holding payment tokens, which brings PCI
-- scope into a project that does not need it: PayPal handles account selection
-- on its own page and COD has nothing to save.
--
-- Natural primary key, per the Conventions section — reference data uses its
-- own code rather than a surrogate UUID, the same rule that makes
-- countries.code an ISO 3166-1 alpha-2 value.
CREATE TABLE payment_methods (
    code                     VARCHAR(20)  PRIMARY KEY,
    name                     VARCHAR(100) NOT NULL,
    requires_online_capture  BOOLEAN      NOT NULL,
    is_active                BOOLEAN      NOT NULL DEFAULT true,
    display_order            INT          NOT NULL DEFAULT 0,
    created_at               TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at               TIMESTAMPTZ  NOT NULL DEFAULT now()
);

-- Seeded here rather than by a seed job: these two codes ARE the store's
-- payment options, the tech stack names both, and `method_code` on payments is
-- a foreign key to them — so an empty table would make every payment insert
-- fail. requires_online_capture is the column that distinguishes them:
-- PayPal must be captured through a provider, COD is collected by a human.
INSERT INTO payment_methods (code, name, requires_online_capture, display_order) VALUES
    ('PAYPAL', 'PayPal',           true,  1),
    ('COD',    'Cash on Delivery', false, 2);


-- -----------------------------------------------------------------------------
--  payments — one row per order, the current financial state of that order.
-- -----------------------------------------------------------------------------
-- NO FOREIGN KEY on order_id or customer_id, and that is the architecture
-- rather than an omission: orders live in order-service's database and
-- customers in customer-service's, and a service never reaches into another's
-- data. order_number is snapshotted alongside so support can look a payment up
-- by the number a customer quotes without a cross-service call.
CREATE TABLE payments (
    id                  UUID          PRIMARY KEY,
    order_id            UUID          NOT NULL,
    order_number        VARCHAR(20)   NOT NULL,
    customer_id         UUID          NOT NULL,
    method_code         VARCHAR(20)   NOT NULL REFERENCES payment_methods (code),
    status              VARCHAR(30)   NOT NULL,
    currency            CHAR(3)       NOT NULL,
    amount              NUMERIC(19,4) NOT NULL,
    captured_amount     NUMERIC(19,4) NOT NULL DEFAULT 0,
    refunded_amount     NUMERIC(19,4) NOT NULL DEFAULT 0,
    provider_reference  VARCHAR(100),
    idempotency_key     VARCHAR(100)  NOT NULL,
    created_at          TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at          TIMESTAMPTZ   NOT NULL DEFAULT now(),

    -- An order cannot acquire a second payment record.
    CONSTRAINT uq_payments_order UNIQUE (order_id),

    -- THE ANTI-DOUBLE-CHARGE GUARANTEE. The client generates the key before
    -- submitting; a retried request carries the same key and the duplicate
    -- insert fails rather than charging twice. Network timeouts during payment
    -- are common and this is the only reliable defence.
    CONSTRAINT uq_payments_idempotency_key UNIQUE (idempotency_key),

    -- You cannot capture more than was owed, or refund more than was captured.
    CONSTRAINT ck_payments_captured_within_amount CHECK (captured_amount <= amount),
    CONSTRAINT ck_payments_refunded_within_captured CHECK (refunded_amount <= captured_amount)
);

-- A customer's payment history, newest first.
CREATE INDEX idx_payments_customer ON payments (customer_id, created_at DESC);

-- The reconciliation queue: everything still PENDING or AUTHORIZED.
CREATE INDEX idx_payments_status ON payments (status);


-- -----------------------------------------------------------------------------
--  payment_transactions — an append-only ledger of every provider interaction.
-- -----------------------------------------------------------------------------
-- `payments` holds the current state; this holds how it got there.
--
-- ON DELETE RESTRICT, NEVER CASCADE, and this is the one place in the project
-- that deliberately inverts the house pattern. Every other child table here
-- cascades from its parent. Financial records do not: deleting a payment that
-- has transactions must fail loudly, because a cascade would erase the evidence
-- of a charge. RESTRICT is the default for REFERENCES, but it is written out so
-- nobody "completes" this line with CASCADE to match the other services.
--
-- provider_response is JSONB holding the RAW provider payload. When a customer
-- disputes a charge in six months, the exact response PayPal sent is the
-- evidence; parsed columns lose whatever nobody thought to parse.
--
-- NO updated_at COLUMN. That is a documented exception to the standard-columns
-- convention rather than an oversight — a row in an append-only ledger is never
-- updated, so a column claiming otherwise would be a lie.
CREATE TABLE payment_transactions (
    id                  UUID          PRIMARY KEY,
    payment_id          UUID          NOT NULL
                                      REFERENCES payments (id) ON DELETE RESTRICT,
    type                VARCHAR(20)   NOT NULL,
    status              VARCHAR(20)   NOT NULL,
    amount              NUMERIC(19,4) NOT NULL,
    provider_reference  VARCHAR(100),
    provider_response   JSONB,
    error_code          VARCHAR(50),
    error_message       VARCHAR(500),
    created_at          TIMESTAMPTZ   NOT NULL DEFAULT now()
);

-- One payment's history in order.
CREATE INDEX idx_payment_transactions_payment
    ON payment_transactions (payment_id, created_at);

-- WEBHOOK IDEMPOTENCY: PayPal retries webhooks, and this makes a replay a
-- no-op.
--
-- PARTIAL, and the WHERE clause is load-bearing. provider_reference is NULL for
-- a COD transaction, which has no provider; without the predicate the second
-- such row would collide with the first, because a plain UNIQUE in PostgreSQL
-- treats NULLs as distinct only until you add a second non-null column to the
-- key. This is the OPPOSITE choice from TASK-096's NULLS NOT DISTINCT on
-- order_saga_steps, where two NULLs had to collide to stop a step being
-- recorded twice. Here they must not collide, because "no provider" is a
-- legitimate repeated state.
CREATE UNIQUE INDEX uq_payment_transactions_provider_ref
    ON payment_transactions (provider_reference, type)
    WHERE provider_reference IS NOT NULL;


-- -----------------------------------------------------------------------------
--  outbox_events — the fourth table database-design.md lists for this service.
-- -----------------------------------------------------------------------------
-- Created now rather than by TASK-107, because its shape is not this task's to
-- choose: TASK-202 moved OutboxEvent into common.outbox as a single shared
-- @Entity mapping four services' tables, so this one must match those exactly
-- or Hibernate will fail against a column that is not there. Byte-identical to
-- order-service's, including the index name.
--
-- The partial index is what the relay polls: unpublished rows, oldest first.
CREATE TABLE outbox_events (
    id             UUID         PRIMARY KEY,
    aggregate_type VARCHAR(50)  NOT NULL,
    aggregate_id   UUID         NOT NULL,
    event_type     VARCHAR(100) NOT NULL,
    payload        JSONB        NOT NULL,
    correlation_id VARCHAR(64),
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    published_at   TIMESTAMPTZ
);

CREATE INDEX idx_outbox_events_unpublished
    ON outbox_events (created_at)
    WHERE published_at IS NULL;
