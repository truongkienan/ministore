-- The profile half of the customer domain. Credentials live in
-- customer-auth-service and never appear here: no password hash, no token, no
-- login state. The two services share an id and nothing else.
CREATE TABLE customers (
                           id            UUID         PRIMARY KEY,
    -- Deliberately no FK. customer_credentials.customer_id is the matching
    -- value, in another service's database, which this one must never reach
    -- into. The id arrives on CustomerRegistered (TASK-081) and is the token
    -- subject, so an authenticated caller already knows their own.

    -- A replica for display and dashboard search, not the source of truth.
    -- customer-auth-service owns email; this copy is maintained by event so a
    -- profile read never needs a cross-service call.
                           email         VARCHAR(255) NOT NULL,

                           full_name     VARCHAR(150) NOT NULL,
                           phone         VARCHAR(20),
                           date_of_birth DATE,

    -- Nullable on purpose: nothing about buying groceries requires disclosing
    -- it, so the column exists for customers who volunteer it and stays empty
    -- otherwise. The CHECK keeps the values closed rather than free text.
                           gender        VARCHAR(10),

    -- A URL, not a file. There is no upload endpoint in this task; TASK-064's
    -- media handling in catalog-service is the pattern if one is ever wanted.
                           avatar_url    VARCHAR(500),

                           created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
                           updated_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),

                           CONSTRAINT ck_customers_gender
                               CHECK (gender IS NULL OR gender IN ('MALE', 'FEMALE', 'OTHER'))
);

-- database-design.md specifies this for dashboard customer lookup by phone.
CREATE INDEX idx_customers_phone ON customers (phone);

-- No status column, deliberately. customer_credentials.status already answers
-- "may this customer act" with ACTIVE / LOCKED / DISABLED, and a second status
-- here would be a second source of truth for the same question.
--
-- No default_address_id either: database-design.md specifies it as a FK into
-- customer_addresses, which TASK-056 creates, and that table also carries
-- UNIQUE (customer_id) WHERE is_default — the two are redundant and TASK-056
-- should settle which survives.
