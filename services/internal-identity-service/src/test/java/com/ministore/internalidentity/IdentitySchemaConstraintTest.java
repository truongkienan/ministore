package com.ministore.internalidentity;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * What the database refuses — TASK-158.
 *
 * WHY THIS SERVICE. A survey for TASK-158 found 9 of 11 services already
 * testing against a real engine, 25 files asserting constraints and 14
 * asserting transaction behaviour — the project was largely already here. What
 * it found missing was three services with Flyway migrations and NO constraint
 * test at all, and this is the largest of them: six controllers, an RBAC schema
 * of seven tables, and nothing asserting that any of its rules hold.
 *
 * THE RULES HERE ARE LOAD-BEARING FOR AUTHORIZATION, which is why the gap
 * mattered. `uq_permissions_resource_action` is what stops `order:read`
 * existing twice with different ids — and two rows would mean a role granted
 * one of them and checked against the other, silently refusing a permission
 * the administrator had granted. `ON DELETE RESTRICT` on `internal_user_roles`
 * is what stops a role in use being deleted out from under its holders.
 *
 * AGAINST THE REAL POSTGRES, because that is the only thing that can answer.
 * These are CHECK constraints, UNIQUE indexes and foreign keys — an in-memory
 * substitute either does not implement them or implements them differently,
 * and `docs/testing.md` records why this project does not use one.
 */
@DisplayName("the internal-identity schema")
class IdentitySchemaConstraintTest extends AbstractIntegrationTest {

    /**
     * THIS CLASS MUST CLEAN UP AFTER ITSELF, and the reason is a design
     * decision worth knowing before writing any test in this service.
     *
     * `AbstractIntegrationTest.@BeforeEach` is named `resetMutableTables` and
     * means it literally: it clears `audit_logs`, `internal_refresh_tokens`,
     * `internal_user_roles`, `internal_users` and `service_clients` — and
     * deliberately NOT `roles`, `permissions` or `role_permissions`, because
     * those are SEEDED REFERENCE DATA the rest of the suite depends on.
     * Clearing them would delete ADMIN, CATALOG_MANAGER, ORDER_MANAGER and the
     * permission catalogue out from under every other test here.
     *
     * So a test that WRITES reference data is on its own, and this one does.
     * The first version did not, and failed on its second permission insert —
     * `(probe, read) already exists`, left by the previous method. That is a
     * test depending on its own execution order, which is deterministic per
     * JVM and not guaranteed across platforms: the exact shape of the flake
     * TASK-208 is still chasing in address-service.
     *
     * Everything inserted here is prefixed, so the cleanup is precise rather
     * than a blanket DELETE that would take the seed with it.
     */
    @AfterEach
    void removeProbeReferenceData() {
        jdbc.update("DELETE FROM role_permissions WHERE role_id IN "
            + "(SELECT id FROM roles WHERE name LIKE 'PROBE%')");
        jdbc.update("DELETE FROM internal_user_roles WHERE role_id IN "
            + "(SELECT id FROM roles WHERE name LIKE 'PROBE%')");
        jdbc.update("DELETE FROM roles WHERE name LIKE 'PROBE%'");
        jdbc.update("DELETE FROM permissions WHERE resource LIKE 'probe%'");
    }

    private UUID insertUser(String username, String email, String status) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
            INSERT INTO internal_users (id, username, email, password_hash, full_name, status)
            VALUES (?, ?, ?, 'hash', 'Probe User', ?)
            """, id, username, email, status);
        return id;
    }

    private UUID insertRole(String name, boolean system) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO roles (id, name, is_system) VALUES (?, ?, ?)", id, name, system);
        return id;
    }

    private UUID insertPermission(String resource, String action) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO permissions (id, resource, action) VALUES (?, ?, ?)",
            id, resource, action);
        return id;
    }

    @Nested
    @DisplayName("status is a closed set")
    class StatusCheck {

        /**
         * `ck_internal_users_status` allows ACTIVE, SUSPENDED and DISABLED. The
         * enum in Java is the first line of defence and this is the second: a
         * value reaching the table by any other route — a migration, a manual
         * fix, a future service — is refused rather than stored.
         */
        @Test
        @DisplayName("refuses a status the CHECK constraint does not name")
        void refusesAnUnknownStatus() {
            assertThatThrownBy(() -> insertUser("probe-bad", "bad@example.com", "PENDING"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_internal_users_status");
        }

        @Test
        @DisplayName("accepts each of the three it does name")
        void acceptsTheThree() {
            for (String status : new String[] {"ACTIVE", "SUSPENDED", "DISABLED"}) {
                String tag = "probe-" + status.toLowerCase();
                assertThatCode(() -> insertUser(tag, tag + "@example.com", status))
                    .as("status %s", status)
                    .doesNotThrowAnyException();
            }
        }

        /**
         * A DIFFERENT SET from customer-auth-service's, which allows ACTIVE,
         * LOCKED and DISABLED. The two account domains are separate by design
         * and their lifecycles differ — an internal account is SUSPENDED by an
         * administrator, a customer account is LOCKED by failed logins — so the
         * sets are not interchangeable and a copied value would be refused.
         */
        @Test
        @DisplayName("does NOT accept LOCKED, which is the customer domain's value")
        void doesNotAcceptTheCustomerDomainsStatus() {
            assertThatThrownBy(() -> insertUser("probe-locked", "locked@example.com", "LOCKED"))
                .isInstanceOf(DataIntegrityViolationException.class);
        }
    }

    @Nested
    @DisplayName("identity is unique")
    class Uniqueness {

        @Test
        @DisplayName("refuses a duplicate username")
        void refusesADuplicateUsername() {
            insertUser("probe-dup", "one@example.com", "ACTIVE");

            assertThatThrownBy(() -> insertUser("probe-dup", "two@example.com", "ACTIVE"))
                .isInstanceOf(DataIntegrityViolationException.class);
        }

        /**
         * `email` is CITEXT, so uniqueness is CASE-INSENSITIVE at the database.
         * That is the property worth asserting: a `VARCHAR` column with a plain
         * UNIQUE index would accept `Probe@example.com` beside
         * `probe@example.com` and give one person two accounts, which no
         * application-level check catches once the rows exist.
         */
        @Test
        @DisplayName("refuses an email differing only in case, because the column is CITEXT")
        void emailUniquenessIsCaseInsensitive() {
            insertUser("probe-a", "Probe@Example.com", "ACTIVE");

            assertThatThrownBy(() -> insertUser("probe-b", "probe@example.com", "ACTIVE"))
                .isInstanceOf(DataIntegrityViolationException.class);
        }

        /**
         * `uq_permissions_resource_action`. Two rows for `order:read` would
         * mean a role granted one id and an authorization check reading the
         * other — silently refusing a permission an administrator had granted,
         * with both rows looking correct in isolation.
         */
        @Test
        @DisplayName("refuses the same resource and action twice")
        void refusesADuplicatePermission() {
            insertPermission("probe", "read");

            assertThatThrownBy(() -> insertPermission("probe", "read"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("uq_permissions_resource_action");
        }

        @Test
        @DisplayName("allows the same action on a different resource")
        void allowsTheSameActionElsewhere() {
            insertPermission("probe", "read");

            assertThatCode(() -> insertPermission("probe-other", "read"))
                .doesNotThrowAnyException();
        }
    }

    @Nested
    @DisplayName("references hold")
    class ForeignKeys {

        @Test
        @DisplayName("refuses a role assignment for a user that does not exist")
        void refusesAnOrphanAssignment() {
            UUID role = insertRole("PROBE_ROLE", false);

            assertThatThrownBy(() -> jdbc.update(
                "INSERT INTO internal_user_roles (internal_user_id, role_id) VALUES (?, ?)",
                UUID.randomUUID(), role))
                .isInstanceOf(DataIntegrityViolationException.class);
        }

        /**
         * ON DELETE CASCADE on `internal_user_roles.internal_user_id`: removing
         * an account must not leave assignments pointing at nobody.
         */
        @Test
        @DisplayName("removes a user's role assignments with the user")
        void assignmentsCascadeWithTheUser() {
            UUID user = insertUser("probe-cascade", "cascade@example.com", "ACTIVE");
            UUID role = insertRole("PROBE_CASCADE", false);
            jdbc.update("INSERT INTO internal_user_roles (internal_user_id, role_id) VALUES (?, ?)",
                user, role);

            jdbc.update("DELETE FROM internal_users WHERE id = ?", user);

            Integer remaining = jdbc.queryForObject(
                "SELECT count(*) FROM internal_user_roles WHERE internal_user_id = ?",
                Integer.class, user);
            assertThat(remaining).isZero();
        }

        /**
         * ON DELETE **RESTRICT** on `role_id`, and the asymmetry with CASCADE
         * above is the decision worth pinning: deleting a USER should take its
         * assignments, but deleting a ROLE that people hold must be refused.
         * Cascading there would silently strip permissions from every holder.
         */
        @Test
        @DisplayName("REFUSES to delete a role that is still assigned")
        void refusesToDeleteARoleInUse() {
            UUID user = insertUser("probe-restrict", "restrict@example.com", "ACTIVE");
            UUID role = insertRole("PROBE_RESTRICT", false);
            jdbc.update("INSERT INTO internal_user_roles (internal_user_id, role_id) VALUES (?, ?)",
                user, role);

            assertThatThrownBy(() -> jdbc.update("DELETE FROM roles WHERE id = ?", role))
                .isInstanceOf(DataIntegrityViolationException.class);

            /* And the role is still there, rather than half-deleted. */
            Integer still = jdbc.queryForObject(
                "SELECT count(*) FROM roles WHERE id = ?", Integer.class, role);
            assertThat(still).isOne();
        }

        @Test
        @DisplayName("removes a user's refresh tokens with the user")
        void refreshTokensCascade() {
            UUID user = insertUser("probe-tokens", "tokens@example.com", "ACTIVE");
            jdbc.update("""
                INSERT INTO internal_refresh_tokens (id, internal_user_id, token_hash, expires_at)
                VALUES (?, ?, 'hash-probe', now() + interval '1 hour')
                """, UUID.randomUUID(), user);

            jdbc.update("DELETE FROM internal_users WHERE id = ?", user);

            Integer remaining = jdbc.queryForObject(
                "SELECT count(*) FROM internal_refresh_tokens WHERE internal_user_id = ?",
                Integer.class, user);
            assertThat(remaining).isZero();
        }
    }

    @Nested
    @DisplayName("defaults the application relies on")
    class Defaults {

        /**
         * `must_change_password DEFAULT TRUE` is not cosmetic — v11.19 records
         * that it makes the forced password change EVERY internal user's first
         * login rather than a fresh-database edge case, which is what TASK-140
         * had to funnel account creation through. A default of FALSE would open
         * every new account with the password whoever created it chose.
         */
        @Test
        @DisplayName("a new user must change their password")
        void mustChangePasswordDefaultsTrue() {
            UUID user = insertUser("probe-default", "default@example.com", "ACTIVE");

            Boolean must = jdbc.queryForObject(
                "SELECT must_change_password FROM internal_users WHERE id = ?",
                Boolean.class, user);
            assertThat(must).isTrue();
        }

        @Test
        @DisplayName("a new user starts with no failed logins and is not a system role")
        void countersStartAtZero() {
            UUID user = insertUser("probe-counters", "counters@example.com", "ACTIVE");
            UUID role = insertRole("PROBE_DEFAULTS", false);

            assertThat(jdbc.queryForObject(
                "SELECT failed_login_attempts FROM internal_users WHERE id = ?",
                Integer.class, user)).isZero();
            assertThat(jdbc.queryForObject(
                "SELECT is_system FROM roles WHERE id = ?", Boolean.class, role)).isFalse();
        }
    }
}
