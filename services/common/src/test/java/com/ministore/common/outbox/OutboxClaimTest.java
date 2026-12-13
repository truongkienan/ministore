package com.ministore.common.outbox;

import com.ministore.common.testsupport.RepoSources;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The relay's claim is aggregate-scoped and takes a lock — TASK-216.
 *
 * ---------------------------------------------------------------------------
 * WHY THIS CANNOT BE LEFT TO THE RELAY TESTS.
 * ---------------------------------------------------------------------------
 * All five {@code OutboxRelayTest}s drive exactly ONE relay, and so does
 * {@code EventFlowIntegrationTest}. A claim with no lock at all — which is what
 * this project shipped from TASK-202 until TASK-216 — passes every one of them,
 * and so does a row-level {@code FOR UPDATE SKIP LOCKED}, which is what
 * TASK-216 originally proposed and which does NOT preserve per-aggregate order.
 * {@code OutboxConcurrentRelayTest} in order-service is the only test that can
 * tell the three apart, because it is the only one that runs two relays.
 *
 * That test needs PostgreSQL and a broker. This one needs neither, which is the
 * point: it fails in milliseconds if the claim is rewritten as an
 * innocent-looking derived method — and a derived method is exactly what
 * somebody tidying away a native query would reach for. The same shape as
 * {@code OutboxPairingTest} and {@code EnvelopeCoverageTest}: the mechanism is
 * asserted where no single service can see it.
 *
 * ---------------------------------------------------------------------------
 * COMMENTS ARE STRIPPED, AND HERE THAT IS NOT A PRECAUTION.
 * ---------------------------------------------------------------------------
 * {@code OutboxEventRepository}'s javadoc NAMES the removed unlocked method,
 * because explaining why the claim is shaped this way requires naming what it
 * replaced. A guard reading raw text would find
 * {@code findByPublishedAtIsNullOrderByCreatedAtAsc} in that prose and conclude
 * the defect was still present — v12.3's trap, where nine correct services were
 * accused because each explained the requirement in a comment above satisfying
 * it.
 */
@DisplayName("the outbox claim is aggregate-scoped and locks")
class OutboxClaimTest {

    /** Surefire runs from {@code services/common}, so these are relative to it. */
    private static final Path REPOSITORY = Path.of(
        "src/main/java/com/ministore/common/outbox/OutboxEventRepository.java");
    private static final Path RELAY = Path.of(
        "src/main/java/com/ministore/common/outbox/AbstractOutboxRelay.java");

    private static final String AGGREGATE_INDEX = "idx_outbox_events_unpublished_aggregate";

    @Test
    @DisplayName("the claim skips rows another replica holds rather than waiting or ignoring them")
    void theClaimTakesALock() throws IOException {
        assertThat(code(REPOSITORY))
            .as("without SKIP LOCKED a second replica BLOCKS on the first, which works "
                + "and scales to exactly one replica; without FOR UPDATE at all it takes "
                + "the same rows and publishes them twice")
            .contains("FOR UPDATE SKIP LOCKED");
    }

    @Test
    @DisplayName("the claim isolates one row per aggregate, so an aggregate cannot be split")
    void theClaimIsScopedToWholeAggregates() throws IOException {
        assertThat(code(REPOSITORY))
            .as("the NOT EXISTS is what makes the locked row the aggregate's only "
                + "candidate; without it SKIP LOCKED hands replica B the next row of the "
                + "aggregate replica A is already publishing — measured on PostgreSQL 17")
            .contains("NOT EXISTS")
            .contains("i.aggregate_id = o.aggregate_id");
    }

    @Test
    @DisplayName("ties on created_at are broken by the row value, not left to the index")
    void theClaimComparesTheRowValue() throws IOException {
        assertThat(collapseWhitespace(code(REPOSITORY)))
            .as("two events of one aggregate are written in one transaction and can share "
                + "a timestamp; comparing created_at alone makes BOTH of them the oldest "
                + "row, so the aggregate is claimed twice and then split between replicas")
            .contains("(i.created_at, i.id) < (o.created_at, o.id)");
    }

    @Test
    @DisplayName("the relay claims before it reads, and reads only what it claimed")
    void theRelayPublishesOnlyClaimedAggregates() throws IOException {
        String relay = code(RELAY);

        assertThat(relay)
            .as("a relay that reads without claiming is the pre-TASK-216 defect itself")
            .contains("claimAggregates(");
        assertThat(relay)
            .as("the fetch must be filtered by the claimed ids — an unfiltered fetch "
                + "republishes rows another replica is holding, and every single-relay "
                + "test still passes")
            .contains("findByPublishedAtIsNullAndAggregateIdInOrderByCreatedAtAscIdAsc(");
    }

    /**
     * NO UNFILTERED FINDER MAY EXIST AT ALL, and this assertion exists because a
     * probe went UNCAUGHT here.
     *
     * The probe re-added {@code findByPublishedAtIsNullOrderByCreatedAtAsc} and
     * made the aggregate-filtered method a {@code default} delegating to it. The
     * relay's call site is unchanged, so every assertion above still passed —
     * while the relay published every unpublished row in the table, rows another
     * replica was holding included. {@code OutboxConcurrentRelayTest} caught it;
     * this guard did not. That is the honest reason the expensive test is not
     * redundant, and it is recorded rather than quietly fixed.
     *
     * So the guard now asserts the ABSENCE of the wrong shape as well as the
     * presence of the right one. Any {@code findByPublishedAtIsNull...} that
     * does not also scope by {@code AggregateIdIn} reads the whole table by
     * definition, whatever calls it.
     */
    @Test
    @DisplayName("no unfiltered whole-table finder survives anywhere on the repository")
    void theRepositoryDeclaresNoUnscopedFinder() throws IOException {
        List<String> unscoped = new ArrayList<>();
        for (String line : code(REPOSITORY).split(String.valueOf((char) 10))) {
            if (line.contains("findByPublishedAtIsNull") && !line.contains("AggregateIdIn")) {
                unscoped.add(line.trim());
            }
        }

        assertThat(unscoped)
            .as("a finder on published_at alone reads the WHOLE table regardless of which "
                + "aggregates this replica claimed — and reintroducing it as a delegate "
                + "leaves every call site looking correct")
            .isEmpty();
    }

    /**
     * THE ONE THAT CLOSES THE CLASS RATHER THAN THE INSTANCE.
     *
     * Five services own an {@code outbox_events} table today. A sixth arriving
     * with the table and no aggregate index gets a claim whose NOT EXISTS probe
     * rescans the unpublished rows for every candidate row — quadratic exactly
     * when the outbox has a backlog and the relay most needs to be fast. It
     * would be correct and slow, which is the kind of defect nobody finds until
     * it matters.
     *
     * Reads the migrations as text, because {@code common} cannot see the other
     * modules on its test classpath — the reason {@code OutboxPairingTest} and
     * {@code RouteCoverageTest} give for the same approach.
     */
    @Test
    @DisplayName("every service with an outbox table indexes it for the aggregate claim")
    void everyOutboxTableHasTheAggregateClaimIndex() throws IOException {
        List<String> withTable = new ArrayList<>();
        List<String> withIndex = new ArrayList<>();

        for (Path service : services()) {
            Path migrations = service.resolve("src/main/resources/db/migration");
            if (!Files.isDirectory(migrations)) {
                continue;
            }
            String all = concatenatedMigrations(migrations);
            if (all.contains("CREATE TABLE outbox_events")) {
                withTable.add(service.getFileName().toString());
            }
            if (all.contains(AGGREGATE_INDEX)) {
                withIndex.add(service.getFileName().toString());
            }
        }

        assertThat(withTable)
            .as("the five relay-running services should still own an outbox table")
            .hasSizeGreaterThanOrEqualTo(5);
        assertThat(new TreeSet<>(withIndex))
            .as("a service with an outbox table but no %s has a correct claim that "
                + "degrades to a scan per candidate row", AGGREGATE_INDEX)
            .containsExactlyElementsOf(new TreeSet<>(withTable));
    }

    private static List<Path> services() throws IOException {
        try (Stream<Path> children = Files.list(RepoSources.services())) {
            return children.filter(Files::isDirectory).sorted().toList();
        }
    }

    private static String concatenatedMigrations(Path migrations) throws IOException {
        StringBuilder all = new StringBuilder();
        try (Stream<Path> files = Files.list(migrations)) {
            List<Path> sql = files.filter(f -> f.toString().endsWith(".sql")).sorted().toList();
            for (Path file : sql) {
                all.append(Files.readString(file, StandardCharsets.UTF_8)).append((char) 10);
            }
        }
        return all.toString();
    }

    /**
     * The file with its comments removed.
     *
     * THE SIXTH JAVA-COMMENT STRIPPER IN THIS MODULE, and copying one rather
     * than sharing it is a choice. Measured: four guards use a regex pair named
     * {@code withoutComments}, and {@code CodingRulesTest} uses this character
     * scanner — two implementations, not one, and a further five guards strip
     * YAML comments, which is a different job entirely.
     *
     * Promoting either into {@code RepoSources} would make working guards depend
     * on one implementation in the same change that alters the outbox — and
     * both carry the same weakness, which should be fixed before it is shared:
     * each treats {@code //} inside a STRING LITERAL as a comment start, so a
     * guard run over a file with a URL in code silently loses the rest of that
     * line. Neither file read here contains one. Raised as TASK-217.
     */
    private static String code(Path file) throws IOException {
        String text = normalise(Files.readString(file, StandardCharsets.UTF_8));
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            if (text.startsWith("/*", i)) {
                int end = text.indexOf("*/", i + 2);
                i = end < 0 ? text.length() : end + 1;
            } else if (text.startsWith("//", i)) {
                int end = text.indexOf((char) 10, i);
                i = end < 0 ? text.length() : end - 1;
            } else {
                out.append(text.charAt(i));
            }
        }
        return out.toString();
    }

    /**
     * Carriage returns dropped by CHARACTER CODE rather than by an escape
     * sequence. This machine writes CRLF and a CI checkout is LF (v13.0), so the
     * guard has to tolerate both — and a literal escape written into this file
     * through a generator is the one that has collapsed repeatedly (v14.13).
     */
    private static String normalise(String text) {
        return text.replace(String.valueOf((char) 13), "");
    }

    private static String collapseWhitespace(String text) {
        StringBuilder out = new StringBuilder(text.length());
        boolean inGap = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isWhitespace(c)) {
                inGap = true;
            } else {
                if (inGap && out.length() > 0) {
                    out.append(' ');
                }
                inGap = false;
                out.append(c);
            }
        }
        return out.toString();
    }
}
