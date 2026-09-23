-- Customer credentials and refresh tokens.
-- Schema per docs/database-design.md, customer-auth-service section.

CREATE EXTENSION IF NOT EXISTS citext;

CREATE TABLE customer_credentials (
                                      id                    UUID         PRIMARY KEY,
                                      customer_id           UUID         NOT NULL UNIQUE,
                                      email                 CITEXT       NOT NULL UNIQUE,
                                      password_hash         VARCHAR(255) NOT NULL,
                                      email_verified        BOOLEAN      NOT NULL DEFAULT FALSE,
                                      status                VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE',
                                      failed_login_attempts SMALLINT     NOT NULL DEFAULT 0,
                                      locked_until          TIMESTAMPTZ,
                                      created_at            TIMESTAMPTZ  NOT NULL DEFAULT now(),
                                      updated_at            TIMESTAMPTZ  NOT NULL DEFAULT now(),
                                      CONSTRAINT ck_customer_credentials_status
                                          CHECK (status IN ('ACTIVE', 'LOCKED', 'DISABLED'))
);

CREATE TABLE refresh_tokens (
                                id               UUID         PRIMARY KEY,
                                customer_id      UUID         NOT NULL,
                                token_hash       VARCHAR(255) NOT NULL UNIQUE,
                                expires_at       TIMESTAMPTZ  NOT NULL,
                                revoked_at       TIMESTAMPTZ,
                                replaced_by      UUID         REFERENCES refresh_tokens (id),
                                user_agent       VARCHAR(255),
                                ip_address       INET,
                                created_at       TIMESTAMPTZ  NOT NULL DEFAULT now(),
                                updated_at       TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE INDEX idx_refresh_tokens_customer_id ON refresh_tokens (customer_id);
CREATE INDEX idx_refresh_tokens_expires_at  ON refresh_tokens (expires_at);

CREATE TABLE outbox_events (
                               id             UUID         PRIMARY KEY,
                               aggregate_type VARCHAR(50)  NOT NULL,
                               aggregate_id   UUID         NOT NULL,
                               event_type     VARCHAR(100) NOT NULL,
                               payload        JSONB        NOT NULL,
                               created_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
                               published_at   TIMESTAMPTZ
);

CREATE INDEX idx_outbox_events_unpublished
    ON outbox_events (created_at)
    WHERE published_at IS NULL;
