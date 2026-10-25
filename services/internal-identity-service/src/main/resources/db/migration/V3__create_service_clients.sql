-- The client registry authentication.md deferred: "Requires a client registry
-- that does not yet exist." database-design.md defines no such table across its
-- 35, which is the other half of why issuance was deferred.
--
-- Designed against cart-service -> catalog-service as the first real caller,
-- which is what that deferral asked for.
CREATE TABLE service_clients (
    -- The service's own name, not a generated id. It becomes the token subject
    -- as svc:{client_id}, so an audit record reads "cart-service did this"
    -- rather than carrying an opaque uuid nobody can resolve.
                                 client_id      VARCHAR(64)  PRIMARY KEY,

    -- BCrypt at cost 12, the same as internal_users.password_hash. A client
    -- secret is a password: it is presented repeatedly by a machine and must
    -- never be readable from the database.
                                 secret_hash    VARCHAR(255) NOT NULL,

                                 display_name   VARCHAR(100) NOT NULL,

    -- Carried into the token's scope claim per authentication.md. Recorded but
    -- NOT enforced yet: every internal decoder maps authorities only for
    -- typ=access, so a service token authenticates with no authorities at all.
    -- That is correct for ProductLookup, which requires authentication only,
    -- and this column is the hook for the first caller that needs more.
                                 scopes         TEXT[]       NOT NULL DEFAULT '{}',

                                 status         VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE',

    -- Not a credential, just the operational question "is anything still using
    -- this client?" — which is what you need before rotating or removing it.
                                 last_issued_at TIMESTAMPTZ,

                                 created_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
                                 updated_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),

                                 CONSTRAINT ck_service_clients_status
                                     CHECK (status IN ('ACTIVE', 'DISABLED'))
);

-- No seed rows. A secret committed to a migration is a secret in git history
-- forever, which is exactly what TASK-197 is supposed to avoid. Clients are
-- registered out of band; the rotation scheme is documented with this task.
