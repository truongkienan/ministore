-- order-service's schema: orders, their lines, their status history, the number
-- allocator, and this service's own outbox. One migration rather than five,
-- following inventory-service's V1 — the tables are created together, reference
-- each other, and splitting them would only invite a partial state.

-- ---------------------------------------------------------------------------
-- orders
-- ---------------------------------------------------------------------------
-- Almost every column here is a SNAPSHOT, and that is the point.
-- database-design.md: without it, "editing a product name rewrites every past
-- invoice, and a price change next month silently changes what a customer paid
-- last month. Order history would become fiction."
--
-- This is the exact inverse of the cart's never-price rule, for the inverse
-- reason: a cart must never show a stale price, an order must never change the
-- price the customer agreed to.

CREATE TABLE orders (
                        id                      UUID          PRIMARY KEY,

    -- Human-readable, e.g. MS-20260921-0001. Allocated from
    -- order_number_sequence below; see the comment there for why not MAX()+1.
                        order_number            VARCHAR(20)   NOT NULL UNIQUE,

    -- No FK: customers live in customer-service's database. The id arrives as
    -- the token subject, so an authenticated caller already knows their own.
                        customer_id             UUID          NOT NULL,

    -- Snapshots, not a join. customer-auth owns the email and customer-service
    -- the name, but an invoice must still read correctly after either changes.
                        customer_email          VARCHAR(255)  NOT NULL,
                        customer_name           VARCHAR(150)  NOT NULL,

    -- EIGHT values, not the six database-design.md's table lists. TASK-093's
    -- state machine names PROCESSING and REFUNDED too, and widening a CHECK
    -- later would be a migration whose only purpose is fixing an omission.
    -- Change Log v9.1.
                        status                  VARCHAR(30)   NOT NULL,

                        payment_method          VARCHAR(20)   NOT NULL,

    -- Inherited from the cart, where TASK-084 already refuses a second
    -- currency. Every line shares it, so no conversion ever happens here
    -- either — PayPal charges one currency per transaction.
                        currency                CHAR(3)       NOT NULL,

    -- NUMERIC(19,4) throughout, never FLOAT. Scale 4 matches the proto's
    -- decimal strings and the Kafka payloads.
                        subtotal_amount         NUMERIC(19,4) NOT NULL,
                        shipping_amount         NUMERIC(19,4) NOT NULL DEFAULT 0,
                        discount_amount         NUMERIC(19,4) NOT NULL DEFAULT 0,
                        total_amount            NUMERIC(19,4) NOT NULL,

    -- The shipping address as plain text. orders references no address id at
    -- all: TASK-056's customer_addresses rows can be edited or deleted, and a
    -- past order must not change when they are.
                        shipping_recipient_name VARCHAR(150)  NOT NULL,
                        shipping_phone          VARCHAR(20)   NOT NULL,
                        shipping_line1          VARCHAR(255)  NOT NULL,
                        shipping_ward_name      VARCHAR(100)  NOT NULL,
                        shipping_province_name  VARCHAR(100)  NOT NULL,
                        shipping_country_name   VARCHAR(100)  NOT NULL,

    -- Analytics only, and nullable for that reason. Not used to display an
    -- order and deliberately not a foreign key — wards live in address-service,
    -- and Vietnam's 2025 reform already moved some between provinces.
                        shipping_ward_code      INT,

                        placed_at               TIMESTAMPTZ   NOT NULL,
                        created_at              TIMESTAMPTZ   NOT NULL DEFAULT now(),
                        updated_at              TIMESTAMPTZ   NOT NULL DEFAULT now(),

                        CONSTRAINT ck_orders_status CHECK (status IN (
                                                                      'PENDING', 'CONFIRMED', 'PAID', 'PROCESSING',
                                                                      'SHIPPED', 'DELIVERED', 'CANCELLED', 'REFUNDED')),

                        CONSTRAINT ck_orders_payment_method CHECK (payment_method IN ('PAYPAL', 'COD')),

    -- Totals must agree. A row that does not add up is a bug that would
    -- otherwise be discovered by a customer reading their invoice.
                        CONSTRAINT ck_orders_total CHECK (
                            total_amount = subtotal_amount + shipping_amount - discount_amount),

                        CONSTRAINT ck_orders_amounts_non_negative CHECK (
                            subtotal_amount >= 0 AND shipping_amount >= 0
                                AND discount_amount >= 0 AND total_amount >= 0)
);

-- The order history page: one customer's orders, newest first.
CREATE INDEX idx_orders_customer_placed ON orders (customer_id, placed_at DESC);

-- The dashboard queue (TASK-096), which filters by status across customers.
CREATE INDEX idx_orders_status ON orders (status);

-- ---------------------------------------------------------------------------
-- order_items
-- ---------------------------------------------------------------------------
-- product_lookup.proto carries sku, product_name, variant_name, unit_code and
-- price precisely so this table can snapshot all five at checkout. Its comment
-- says so.

CREATE TABLE order_items (
                             id            UUID          PRIMARY KEY,
                             order_id      UUID          NOT NULL REFERENCES orders (id) ON DELETE CASCADE,

    -- Both ids, for analytics only, neither a foreign key. variant_id is what
    -- identifies WHAT was bought — a product has many variants — and the task
    -- description's "product id" alone would be ambiguous. Change Log v9.1.
                             variant_id    UUID          NOT NULL,
                             product_id    UUID          NOT NULL,

                             sku           VARCHAR(64)   NOT NULL,
                             product_name  VARCHAR(200)  NOT NULL,
                             variant_name  VARCHAR(150),
                             unit_code     VARCHAR(10)   NOT NULL,
                             unit_price    NUMERIC(19,4) NOT NULL,

                             quantity      INT           NOT NULL,

    -- Frozen, not recomputed. database-design.md: "if rounding rules or tax
    -- handling ever change, last year's totals must stay exactly as charged."
    -- Store a derived value when it must never change again; compute it when it
    -- must always be current.
                             line_total    NUMERIC(19,4) NOT NULL,

                             created_at    TIMESTAMPTZ   NOT NULL DEFAULT now(),

                             CONSTRAINT ck_order_items_quantity CHECK (quantity > 0),
                             CONSTRAINT ck_order_items_unit_price CHECK (unit_price >= 0),
                             CONSTRAINT ck_order_items_line_total CHECK (line_total = unit_price * quantity)
);

CREATE INDEX idx_order_items_order ON order_items (order_id);

-- "How many of this have we sold?" — the only query that reads by variant.
CREATE INDEX idx_order_items_variant ON order_items (variant_id);

-- No updated_at. Documented exception in database-design.md: an order line is
-- never edited after placement.

-- ---------------------------------------------------------------------------
-- order_status_history
-- ---------------------------------------------------------------------------
-- Append-only, and TASK-093 writes exactly one row per transition.

CREATE TABLE order_status_history (
                                      id          UUID         PRIMARY KEY,
                                      order_id    UUID         NOT NULL REFERENCES orders (id) ON DELETE CASCADE,

    -- NULL on the first entry: nothing preceded PENDING.
                                      from_status VARCHAR(30),
                                      to_status   VARCHAR(30)  NOT NULL,

                                      reason      VARCHAR(255),

    -- An internal user id, 'SYSTEM', or 'CUSTOMER'. VARCHAR rather than UUID
    -- because two of the three are not ids, and no FK because internal users
    -- live in internal-identity-service.
                                      changed_by  VARCHAR(100),

                                      created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),

    -- The same eight values as orders.status, since this records transitions
    -- between them. from_status is unconstrained when NULL.
                                      CONSTRAINT ck_order_status_history_to CHECK (to_status IN (
                                                                                                 'PENDING', 'CONFIRMED', 'PAID', 'PROCESSING',
                                                                                                 'SHIPPED', 'DELIVERED', 'CANCELLED', 'REFUNDED')),

                                      CONSTRAINT ck_order_status_history_from CHECK (from_status IS NULL OR from_status IN (
                                                                                                                            'PENDING', 'CONFIRMED', 'PAID', 'PROCESSING',
                                                                                                                            'SHIPPED', 'DELIVERED', 'CANCELLED', 'REFUNDED'))
);

-- The tracking timeline (TASK-095), read in order.
CREATE INDEX idx_order_status_history_order ON order_status_history (order_id, created_at);

-- Append-only: no updated_at (documented exception).

-- ---------------------------------------------------------------------------
-- order_number_sequence
-- ---------------------------------------------------------------------------
-- A table database-design.md does not have, added by Change Log v9.1. The
-- order_number format MS-20260921-0001 was specified; nothing said what
-- allocates the 0001.
--
-- Incremented with INSERT ... ON CONFLICT DO UPDATE ... RETURNING inside the
-- order's own transaction, which is atomic. SELECT MAX(order_number) + 1 would
-- be a read-then-write, so two concurrent checkouts can read the same maximum
-- and collide on orders.order_number's unique index — the same class of defect
-- HINCRBY avoids in the cart.
--
-- A global sequence was rejected despite being simpler: the number would stop
-- being a daily counter, so anyone placing an order could read total order
-- volume off their own order number.

CREATE TABLE order_number_sequence (
                                       sequence_date DATE        NOT NULL PRIMARY KEY,
                                       last_value    INT         NOT NULL,
                                       updated_at    TIMESTAMPTZ NOT NULL DEFAULT now(),

                                       CONSTRAINT ck_order_number_sequence_value CHECK (last_value > 0)
);

-- No index beyond the primary key: the only access is by today's date.

-- ---------------------------------------------------------------------------
-- outbox_events
-- ---------------------------------------------------------------------------
-- The fourth copy, matching inventory-service's exactly — correlation_id present
-- from the start rather than bolted on, which is what catalog needed a V7 for.
-- TASK-092 writes OrderCreated here in the same transaction as the order, which
-- is the whole reason the pattern works.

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
