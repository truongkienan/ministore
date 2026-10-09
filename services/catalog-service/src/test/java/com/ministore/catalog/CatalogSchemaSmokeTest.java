package com.ministore.catalog;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Proves the harness works before any behaviour depends on it: all seven
 * migrations run against a real PostgreSQL, and the objects they create exist.
 */
class CatalogSchemaSmokeTest extends AbstractIntegrationTest {

    @Test
    void allMigrationsApply() {
        Integer applied = jdbc.queryForObject(
            "SELECT count(*) FROM flyway_schema_history WHERE success", Integer.class);
        assertThat(applied).isEqualTo(7);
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
