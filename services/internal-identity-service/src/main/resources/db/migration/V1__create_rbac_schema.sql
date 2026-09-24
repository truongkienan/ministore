-- Internal account domain: employees, roles, permissions, audit.
-- Schema per docs/database-design.md, internal-identity-service section.
-- Shares no table, no user and no token audience with the customer domain.

CREATE EXTENSION IF NOT EXISTS citext;

CREATE TABLE internal_users (
                                id                    UUID         PRIMARY KEY,
                                username              VARCHAR(50)  NOT NULL UNIQUE,
                                email                 CITEXT       NOT NULL UNIQUE,
                                password_hash         VARCHAR(255) NOT NULL,
                                full_name             VARCHAR(150) NOT NULL,
                                status                VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE',
                                must_change_password  BOOLEAN      NOT NULL DEFAULT TRUE,
                                failed_login_attempts SMALLINT     NOT NULL DEFAULT 0,
                                locked_until          TIMESTAMPTZ,
                                last_login_at         TIMESTAMPTZ,
                                created_at            TIMESTAMPTZ  NOT NULL DEFAULT now(),
                                updated_at            TIMESTAMPTZ  NOT NULL DEFAULT now(),
                                CONSTRAINT ck_internal_users_status
                                    CHECK (status IN ('ACTIVE', 'SUSPENDED', 'DISABLED'))
);

CREATE INDEX idx_internal_users_status ON internal_users (status);

CREATE TABLE internal_refresh_tokens (
                                         id               UUID         PRIMARY KEY,
                                         internal_user_id UUID         NOT NULL REFERENCES internal_users (id) ON DELETE CASCADE,
                                         token_hash       VARCHAR(255) NOT NULL UNIQUE,
                                         expires_at       TIMESTAMPTZ  NOT NULL,
                                         revoked_at       TIMESTAMPTZ,
                                         replaced_by      UUID         REFERENCES internal_refresh_tokens (id),
                                         user_agent       VARCHAR(255),
                                         ip_address       INET,
                                         created_at       TIMESTAMPTZ  NOT NULL DEFAULT now(),
                                         updated_at       TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE INDEX idx_internal_refresh_tokens_user ON internal_refresh_tokens (internal_user_id);
CREATE INDEX idx_internal_refresh_tokens_expiry ON internal_refresh_tokens (expires_at);

CREATE TABLE roles (
                       id          UUID         PRIMARY KEY,
                       name        VARCHAR(50)  NOT NULL UNIQUE,
                       description VARCHAR(255),
                       is_system   BOOLEAN      NOT NULL DEFAULT FALSE,
                       created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
                       updated_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE permissions (
                             id          UUID         PRIMARY KEY,
                             resource    VARCHAR(50)  NOT NULL,
                             action      VARCHAR(50)  NOT NULL,
                             description VARCHAR(255),
                             created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
                             updated_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
                             CONSTRAINT uq_permissions_resource_action UNIQUE (resource, action)
);

CREATE INDEX idx_permissions_resource ON permissions (resource);

CREATE TABLE internal_user_roles (
                                     internal_user_id UUID        NOT NULL REFERENCES internal_users (id) ON DELETE CASCADE,
                                     role_id          UUID        NOT NULL REFERENCES roles (id) ON DELETE RESTRICT,
                                     granted_by       UUID        REFERENCES internal_users (id),
                                     created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
                                     PRIMARY KEY (internal_user_id, role_id)
);

CREATE INDEX idx_internal_user_roles_role ON internal_user_roles (role_id);

CREATE TABLE role_permissions (
                                  role_id       UUID        NOT NULL REFERENCES roles (id) ON DELETE CASCADE,
                                  permission_id UUID        NOT NULL REFERENCES permissions (id) ON DELETE RESTRICT,
                                  granted_by    UUID        REFERENCES internal_users (id),
                                  created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
                                  PRIMARY KEY (role_id, permission_id)
);

CREATE INDEX idx_role_permissions_permission ON role_permissions (permission_id);

CREATE TABLE audit_logs (
                            id             UUID         PRIMARY KEY,
                            actor_id       UUID,
                            actor_username VARCHAR(50),
                            action         VARCHAR(100) NOT NULL,
                            resource_type  VARCHAR(50)  NOT NULL,
                            resource_id    VARCHAR(100),
                            before_state   JSONB,
                            after_state    JSONB,
                            ip_address     INET,
                            user_agent     VARCHAR(255),
                            created_at     TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE INDEX idx_audit_logs_actor    ON audit_logs (actor_id, created_at DESC);
CREATE INDEX idx_audit_logs_resource ON audit_logs (resource_type, resource_id);
CREATE INDEX idx_audit_logs_recent   ON audit_logs (created_at DESC);
