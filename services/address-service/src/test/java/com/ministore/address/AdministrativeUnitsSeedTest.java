package com.ministore.address;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The administrative hierarchy is populated by the migration, and the counts are the official
 * ones.
 *
 * <p>TASK-053's expected result is "the hierarchy is populated and row counts per level are
 * verified", and the counts are the assertion rather than a sanity check. The 2025
 * reorganisation produced <b>exactly 34 provinces and 3,321 communes</b>. A seed that loads 33
 * provinces has silently dropped a real place, every address in it becomes unrepresentable, and
 * nothing anywhere fails.
 *
 * <p><b>THIS TEST DELIBERATELY DOES NOT EXTEND {@code AbstractIntegrationTest}, AND THAT IS THE
 * INTERESTING PART.</b> That harness runs {@code DELETE FROM wards/provinces/countries} before
 * every test. It was written when all three were empty - TASK-053 was blocked, so there was
 * nothing to delete - and the moment real reference data arrived it became a reset that
 * destroys it. The first version of this test extended the harness and saw three empty tables
 * milliseconds after Flyway reported "now at version v3".
 *
 * <p>The harness is <b>left alone on purpose</b>. Forty-seven calls to its seed helpers across
 * four classes insert controlled rows - province 1, ward 1 - to test traversal and caching
 * against a known shape, and those collide head-on with real codes. Rewriting them to dodge the
 * real range is churn with real regression risk, for a suite that is testing traversal rather
 * than the seed. So isolation stays where it is useful, and this test steps outside it: its own
 * container, Flyway run once, no reset, nothing shared. It is the only test here that asks what
 * a DEPLOYMENT looks like rather than what a scenario looks like.
 *
 * <p>Related, and recorded so it is not rediscovered: v11.51 found the same shape in
 * internal-identity-service, where {@code resetMutableTables} deliberately spares roles and
 * permissions because they are seeded reference data. address-service's hierarchy is now in
 * exactly that category.
 */
@DisplayName("the administrative hierarchy is seeded with the official units")
class AdministrativeUnitsSeedTest {

    @SuppressWarnings("resource")
    private static final PostgreSQLContainer POSTGRES =
        new PostgreSQLContainer("postgres:17-alpine");

    private static JdbcTemplate jdbc;

    @BeforeAll
    static void migrate() {
        POSTGRES.start();

        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setUrl(POSTGRES.getJdbcUrl());
        ds.setUser(POSTGRES.getUsername());
        ds.setPassword(POSTGRES.getPassword());

        // The real migrations, in order, exactly as a deployment runs them.
        Flyway.configure()
            .dataSource(ds)
            .locations("classpath:db/migration")
            .load()
            .migrate();

        jdbc = new JdbcTemplate(ds);
    }

    @AfterAll
    static void stop() {
        POSTGRES.stop();
    }

    @Test
    @DisplayName("row counts per level match the official figures")
    void rowCountsPerLevelMatchTheOfficialFigures() {
        assertThat(count("countries"))
            .as("one country. Nothing seeded countries before TASK-053, so every province was "
                + "an orphan waiting on a foreign key that had nothing to point at")
            .isEqualTo(1);

        assertThat(count("provinces"))
            .as("34 provinces and centrally governed cities - the count the 1 July 2025 "
                + "reorganisation produced")
            .isEqualTo(34);

        assertThat(count("wards"))
            .as("3,321 communes, wards and special zones. A short count means real places are "
                + "silently missing, and an address in one of them cannot be expressed at all")
            .isEqualTo(3321);
    }

    @Test
    @DisplayName("no ward is an orphan and no fabricated row survives")
    void noWardIsAnOrphanAndNoFabricatedRowSurvives() {
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM wards w LEFT JOIN provinces p ON p.code = w.province_code "
                + "WHERE p.code IS NULL", Integer.class))
            .as("a ward whose province does not exist is unreachable through the cascading "
                + "lookup the whole hierarchy exists to drive")
            .isZero();

        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM wards WHERE type = 'DEV-FIXTURE'", Integer.class))
            .as("""
                The development fixture inserted four wards with codes 900101-900202 so \
                TASK-091 had something to validate against while this task was blocked. They \
                were fabricated and said so. The migration deletes them, because fabricated \
                rows beside real ones in a REFERENCE table is the failure this task exists to \
                end - and they are the more dangerous half, since nothing about a row stops a \
                caller trusting it.""")
            .isZero();
    }

    @Test
    @DisplayName("the data is post-reform, not a pre-2025 set with the right row count")
    void theDataIsPostReform() {
        List<Map<String, Object>> types = jdbc.queryForList(
            "SELECT DISTINCT type FROM wards ORDER BY type");

        assertThat(types).extracting(row -> row.get("type"))
            .as("""
                The 2025 reform left three kinds of commune-level unit, and "Dac khu" - the \
                special zones - is the one a pre-reform dataset has no place for. Its presence \
                is how this test knows it is looking at post-reform data rather than an older \
                set that happens to have been padded to the right number of rows.""")
            .containsExactlyInAnyOrder("Phường", "Xã", "Đặc khu");

        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM information_schema.tables "
                + "WHERE table_schema = 'public' AND table_name = 'districts'", Integer.class))
            .as("the district level was abolished in 2025 and V2 dropped the table; a seed "
                + "that recreated it would be importing a country that no longer exists")
            .isZero();
    }

    @Test
    @DisplayName("a known place resolves to the right province")
    void aKnownPlaceResolves() {
        // This catches a different failure from the counts: every row present but shifted by
        // one, where the counts pass and every single lookup is wrong.
        Map<String, Object> ward = jdbc.queryForMap(
            "SELECT w.name AS ward, w.type AS ward_type, p.name AS province, p.type AS p_type "
                + "FROM wards w JOIN provinces p ON p.code = w.province_code WHERE w.code = 4");

        assertThat(ward.get("ward")).isEqualTo("Phường Ba Đình");
        assertThat(ward.get("ward_type")).isEqualTo("Phường");
        assertThat(ward.get("province")).isEqualTo("Hà Nội");
        assertThat(ward.get("p_type")).isEqualTo("Thành phố");
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class);
    }
}
