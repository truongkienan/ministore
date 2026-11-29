package com.ministore.internalidentity;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import com.ministore.internalidentity.config.BootstrapAdminProperties;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Proves the container starts, Flyway applies both migrations, and citext is
 * available — before any behavioural test depends on all three.
 */
class SchemaSmokeTest extends AbstractIntegrationTest {

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private BootstrapAdminProperties bootstrapAdmin;

    @Test
    void allMigrationsApplied() {
        List<String> versions = jdbc.queryForList(
            "SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank",
            String.class);

        // V4 added by TASK-096 Stage B: audit_logs.source_event_id, the
        // idempotency key that lets a consumed audit event be recorded
        // exactly once under at-least-once delivery.
        //
        // V5 added by TASK-210: audit_logs.action normalised to UPPER_SNAKE and
        // a CHECK constraint keeping it that way. The dashboard's audit filter
        // is an exact match, so a second convention made rows unfindable.
        assertThat(versions).containsExactly("1", "2", "3", "4", "5");
    }

    @Test
    void allEightTablesExist() {
        List<String> tables = jdbc.queryForList(
            "SELECT tablename FROM pg_tables WHERE schemaname = 'public' ORDER BY tablename",
            String.class);

        assertThat(tables).contains(
            "audit_logs", "internal_refresh_tokens", "internal_user_roles",
            "internal_users", "permissions", "role_permissions", "roles", "service_clients");
    }

    @Test
    void seedCountsMatchTheDesign() {
        assertThat(count("permissions")).isEqualTo(21);
        assertThat(count("roles")).isEqualTo(3);
        assertThat(count("role_permissions")).isEqualTo(34);
    }

    /**
     * Asserts the property, not its effect. The base class clears internal_users
     * before every test, so counting rows would pass whether the runner is
     * disabled or not.
     */
    @Test
    void bootstrapAdminIsDisabledInTests() {
        assertThat(bootstrapAdmin.enabled()).isFalse();
    }

    /** citext is an extension, not a built-in — if V1 failed to create it, this is the clearest signal. */
    @Test
    void citextIsAvailableAndCaseInsensitive() {
        Boolean matches = jdbc.queryForObject(
            "SELECT 'Alice@Example.com'::citext = 'alice@example.com'::citext", Boolean.class);

        assertThat(matches).isTrue();
    }

    private int count(String table) {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class);
        return n == null ? 0 : n;
    }
}
