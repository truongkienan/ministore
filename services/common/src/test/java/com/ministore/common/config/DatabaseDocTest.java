package com.ministore.common.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import com.ministore.common.testsupport.RepoSources;

/**
 * Guards TASK-190: {@code docs/database-design.md} specifies the tables that actually exist.
 *
 * <p>TASK-189's audit found two that did not - {@code order_saga_steps} and
 * {@code paypal_webhook_events} - both load-bearing, both specified nowhere. They were missed
 * because the document's own coverage count was MAINTAINED BY ADDITION: each task added what it
 * promised to add, so anything landing unannounced was invisible to the total. **A count
 * maintained by addition drifts the moment something arrives unannounced**, which happened twice.
 *
 * <p>So the count is derived here instead. The migrations are the oracle: a table exists if and
 * only if a Flyway script creates it.
 *
 * <p>Text, no Docker, no database.
 */
@DisplayName("the database document specifies the tables that exist")
class DatabaseDocTest {

    private static final Path ROOT = Path.of("..", "..").normalize();
    private static final Path DESIGN = ROOT.resolve("docs/database-design.md");

    private static final Pattern CREATE_TABLE = Pattern.compile(
        "(?is)create\s+table\s+(?:if\s+not\s+exists\s+)?\"?([a-z_0-9]+)");
    private static final Pattern DROP_TABLE = Pattern.compile(
        "(?is)drop\s+table\s+(?:if\s+exists\s+)?\"?([a-z_0-9]+)");

    /** 92, written as a code point: a backslash escape has collapsed twice in this session. */
    private static final char BACKSLASH = (char) 92;

    /**
     * Specified in the ownership map and deliberately NOT created by any migration. Reviews were
     * accepted into catalog-service by TASK-003 and specified by TASK-006, and never built - what
     * exists is the consequence, {@code products.average_rating} and {@code review_count}.
     *
     * <p>Listed rather than removed because the DECISION stands and the columns exist for it. A
     * table arriving here without a migration is unbuilt scope; a table arriving in a migration
     * without a specification is the defect this class exists for.
     */
    private static final Set<String> SPECIFIED_BUT_UNBUILT = Set.of("product_reviews");

    private static String read(Path p) throws IOException {
        return Files.readString(p, StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    /**
     * Every table the migrations leave in place, per service.
     *
     * <p>CREATE and DROP are applied IN FILE ORDER within each script, not all creates then all
     * drops. An earlier draft did the latter and reported {@code wards} as missing - V2 drops it
     * and recreates it in the same file, so processing the drop last deleted a table that is
     * very much there. The audit script was wrong, not the system.
     */
    private static Map<String, Set<String>> tablesPerService() throws IOException {
        Map<String, Set<String>> perService = new LinkedHashMap<>();
        try (Stream<Path> paths = RepoSources.under("main").stream()) {
            List<Path> scripts = paths.filter(Files::isRegularFile)
                .filter(p -> p.toString().replace(BACKSLASH, '/').contains("/db/migration/"))
                .filter(p -> p.getFileName().toString().endsWith(".sql"))
                .sorted()
                .toList();
            for (Path script : scripts) {
                String service = RepoSources.services().relativize(script).getName(0).toString();
                Set<String> tables = perService.computeIfAbsent(service, k -> new TreeSet<>());
                for (String statement : read(script).split(";")) {
                    Matcher created = CREATE_TABLE.matcher(statement);
                    if (created.find()) {
                        tables.add(created.group(1).toLowerCase(Locale.ROOT));
                        continue;
                    }
                    Matcher dropped = DROP_TABLE.matcher(statement);
                    if (dropped.find()) {
                        tables.remove(dropped.group(1).toLowerCase(Locale.ROOT));
                    }
                }
            }
        }
        return perService;
    }

    @Test
    @DisplayName("every table a migration creates is specified in the document")
    void everyRealTableIsSpecified() throws IOException {
        Map<String, Set<String>> perService = tablesPerService();
        Set<String> all = new LinkedHashSet<>();
        perService.values().forEach(all::addAll);

        assertThat(all)
            .as("the scan found tables - a pattern matching none would pass this test for any "
                + "possible document")
            .hasSizeGreaterThanOrEqualTo(30)
            .contains("orders", "payments", "inventories", "customers");

        String design = read(DESIGN).toLowerCase(Locale.ROOT);
        for (String table : all) {
            assertThat(design)
                .as("`%s` is created by a migration and appears nowhere in "
                    + "docs/database-design.md. Two such tables went unspecified for whole "
                    + "phases, both load-bearing (TASK-190)", table)
                .contains(table);
        }
    }

    @Test
    @DisplayName("a table the document specifies but nothing creates is named as unbuilt")
    void specifiedButUnbuiltTablesAreNamedAsSuch() throws IOException {
        Map<String, Set<String>> perService = tablesPerService();
        Set<String> all = new LinkedHashSet<>();
        perService.values().forEach(all::addAll);

        for (String unbuilt : SPECIFIED_BUT_UNBUILT) {
            assertThat(all)
                .as("%s is listed as specified-but-unbuilt; if a migration now creates it, "
                    + "delete it from that set and specify it properly", unbuilt)
                .doesNotContain(unbuilt);
            assertThat(read(DESIGN))
                .as("%s is in the ownership map with no migration behind it, and the document "
                    + "must say so - a reader comparing the map against a live database should "
                    + "know whether a missing table is unbuilt scope or a wrong decision", unbuilt)
                .contains("NO MIGRATION CREATES IT");
        }
    }

    @Test
    @DisplayName("the coverage count is derived rather than maintained by addition")
    void theCoverageCountIsDerived() throws IOException {
        assertThat(read(DESIGN))
            .as("a count assembled from what each task promised to add is invisible to anything "
                + "that lands unannounced, which happened twice (TASK-190)")
            .contains("counted from the migrations");
    }
}
