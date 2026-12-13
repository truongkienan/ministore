package com.ministore.catalog;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Proves the harness works before any behaviour depends on it: all eight
 * migrations run against a real PostgreSQL, and the objects they create exist.
 */
class CatalogSchemaSmokeTest extends AbstractIntegrationTest {

    /**
     * THE COUNT IS HARDCODED ON PURPOSE, as inventory-service's twin spells out:
     * it is here so that a migration which silently does not run is visible, and
     * so that a migration which is ADDED has to be acknowledged. Deriving it
     * from the number of files in {@code db/migration} would make it pass
     * automatically and throw away both properties.
     *
     * Eight since TASK-216 added V8__outbox_aggregate_claim_index.sql. This
     * failing on 7-vs-8 was the correct outcome - and it was CI that caught it,
     * because the local run before the push covered only that module's
     * OutboxRelayTest rather than its suite.
     */
    @Test
    void allMigrationsApply() {
        Integer applied = jdbc.queryForObject(
            "SELECT count(*) FROM flyway_schema_history WHERE success", Integer.class);
        assertThat(applied).isEqualTo(8);
    }

    @Test
    void everyTableExists() {
        List<String> tables = jdbc.queryForList(
            "SELECT tablename FROM pg_tables WHERE schemaname = 'public' ORDER BY tablename",
            String.class);

        assertThat(tables).contains(
            "categories", "outbox_events", "product_categories",
            "product_images", "product_variants", "products", "units");
    }

    @Test
    void unitsAreSeeded() {
        List<String> codes = jdbc.queryForList(
            "SELECT code FROM units ORDER BY code", String.class);
        assertThat(codes).containsExactly("bunch", "g", "kg", "piece");
    }

    /** The generated column and its GIN index, which V5 drops and recreates. */
    @Test
    void searchVectorIsGeneratedAndUnaccented() {
        String expression = jdbc.queryForObject(
            "SELECT generation_expression FROM information_schema.columns "
                + "WHERE table_name = 'products' AND column_name = 'search_vector'",
            String.class);

        assertThat(expression).contains("immutable_unaccent").contains("'simple'");

        Integer ginIndexes = jdbc.queryForObject(
            "SELECT count(*) FROM pg_indexes "
                + "WHERE tablename = 'products' AND indexdef LIKE '%USING gin%'",
            Integer.class);
        assertThat(ginIndexes).isEqualTo(1);
    }

    /** The two partial uniques that permit zero but forbid two. */
    @Test
    void partialUniqueIndexesExist() {
        List<String> partial = jdbc.queryForList(
            "SELECT indexname FROM pg_indexes WHERE schemaname = 'public' "
                + "AND indexdef LIKE '%WHERE%' ORDER BY indexname",
            String.class);

        assertThat(partial).contains(
            "idx_outbox_events_unpublished",
            "uq_product_images_one_primary",
            "uq_product_variants_one_default");
    }
}
