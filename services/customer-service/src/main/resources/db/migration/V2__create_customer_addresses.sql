-- The address book. customers owns the account reference; this owns the places
-- things get delivered to.
CREATE TABLE customer_addresses (
                                    id             UUID         PRIMARY KEY,
                                    customer_id    UUID         NOT NULL
                                        REFERENCES customers (id) ON DELETE CASCADE,

    -- May differ from the account holder: people have things delivered to
    -- relatives, offices and neighbours.
                                    recipient_name VARCHAR(150) NOT NULL,
                                    phone          VARCHAR(20)  NOT NULL,
                                    line1          VARCHAR(255) NOT NULL,

    -- Cross-service, so no foreign keys. address-service owns the hierarchy and
    -- this service must never reach into its database; the codes are validated
    -- over REST when the address is written.
    --
    -- No district. Vietnam's 2025 reform abolished that tier and
    -- address-service's V2 dropped the table.
                                    ward_code      INT          NOT NULL,
                                    province_code  INT          NOT NULL,
                                    country_code   CHAR(2)      NOT NULL,

    -- Denormalized on purpose. Rendering one address needs all three names, so
    -- without the copies a list of five addresses would mean fifteen
    -- cross-service calls. The codes stay for correctness; the names are here
    -- so reads never leave this service.
                                    ward_name      VARCHAR(100) NOT NULL,
                                    province_name  VARCHAR(100) NOT NULL,
                                    country_name   VARCHAR(100) NOT NULL,

                                    is_default     BOOLEAN      NOT NULL DEFAULT false,

                                    created_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
                                    updated_at     TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE INDEX idx_customer_addresses_customer ON customer_addresses (customer_id);

-- At most one default per customer, enforced by the database rather than by
-- application code that would have to be correct in every write path. A partial
-- unique index permits zero defaults and forbids two — the same mechanism
-- catalog uses for a product's primary image.
--
-- It also dictates the order of writes: clearing the old default must happen
-- before setting the new one, or the index rejects the second statement.
CREATE UNIQUE INDEX uq_customer_addresses_default
    ON customer_addresses (customer_id)
    WHERE is_default;
