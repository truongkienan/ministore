package com.ministore.common.outbox;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * An outbox table and a relay come in pairs — TASK-148.
 *
 * ---------------------------------------------------------------------------
 * EITHER HALF ALONE FAILS SILENTLY, AND THEY FAIL DIFFERENTLY.
 * ---------------------------------------------------------------------------
 * **A table with no relay** is the worse one. Every write succeeds, the rows
 * accumulate, and `publishedAt` stays null forever — so the service looks
 * healthy, the database grows, and no consumer ever hears anything. There is
 * no error anywhere: the producing transaction committed exactly as intended.
 * The symptom is an order that never progresses, traced eventually to a topic
 * nobody is publishing to.
 *
 * **A relay with no table** is loud by comparison — the first poll fails on a
 * missing relation — but it is still worth asserting, because it means a
 * service was wired to publish events it has no way to record.
 *
 * ---------------------------------------------------------------------------
 * WHY THIS IS NOT COVERED BY THE PER-SERVICE TESTS.
 * ---------------------------------------------------------------------------
 * catalog-service, inventory-service and order-service each have an
 * `OutboxRelayTest` proving the shared mechanism drains their rows.
 * payment-service and customer-auth-service have no such test — and no test
 * inside a service can notice that a DIFFERENT service is missing half its
 * outbox. That is the gap `RouteCoverageTest` and `ServicePortTest` exist to
 * close for routing and ports, and this is the same shape for events.
 *
 * Source and migration text rather than reflection, for the reason those two
 * record: `common` cannot see the other modules on its test classpath.
 */
@DisplayName("an outbox table and a relay come in pairs")
class OutboxPairingTest {

    private static Path repositoryRoot() {
        return Path.of("").toAbsolutePath().getParent().getParent();
    }

    private static List<Path> services() throws IOException {
        try (Stream<Path> children = Files.list(repositoryRoot().resolve("services"))) {
            return children
                .filter(Files::isDirectory)
                .filter(path -> !path.getFileName().toString().equals("common"))
                .sorted()
                .toList();
        }
    }

    /** Services whose migrations create `outbox_events`. */
    private static Set<String> withTable() throws IOException {
        Set<String> found = new TreeSet<>();

        for (Path service : services()) {
            Path migrations = service.resolve("src/main/resources/db/migration");
            if (!Files.isDirectory(migrations)) {
                continue;
            }
            try (Stream<Path> files = Files.list(migrations)) {
                boolean creates = files
                    .filter(path -> path.toString().endsWith(".sql"))
                    .anyMatch(path -> {
                        try {
                            return Files.readString(path).contains("CREATE TABLE outbox_events");
                        } catch (IOException e) {
                            throw new IllegalStateException(path.toString(), e);
                        }
                    });
                if (creates) {
                    found.add(service.getFileName().toString());
                }
            }
        }
        return found;
    }

    /** Services with a relay that extends the shared one. */
    private static Set<String> withRelay() throws IOException {
        Set<String> found = new TreeSet<>();

        for (Path service : services()) {
            Path main = service.resolve("src/main/java");
            if (!Files.isDirectory(main)) {
                continue;
            }
            try (Stream<Path> tree = Files.walk(main)) {
                boolean relays = tree
                    .filter(path -> path.getFileName().toString().equals("OutboxRelay.java"))
                    .anyMatch(path -> {
                        try {
                            return Files.readString(path).contains("extends AbstractOutboxRelay");
                        } catch (IOException e) {
                            throw new IllegalStateException(path.toString(), e);
                        }
                    });
                if (relays) {
                    found.add(service.getFileName().toString());
                }
            }
        }
        return found;
    }

    /**
     * A TABLE WITH NO RELAY IS THE DANGEROUS HALF.
     *
     * Rows accumulate with `publishedAt` null forever. Nothing errors — the
     * producing transaction committed exactly as intended — and the first
     * symptom is an order that never progresses.
     */
    @Test
    void everyOutboxTableHasARelayToDrainIt() throws IOException {
        Set<String> orphanedTables = withTable().stream()
            .filter(service -> !withRelayQuietly().contains(service))
            .collect(Collectors.toCollection(TreeSet::new));

        assertThat(orphanedTables)
            .as("""
                These services write to outbox_events and have no relay extending \
                AbstractOutboxRelay, so the rows are never published. NOTHING \
                FAILS: the write commits, publishedAt stays null, the table grows \
                and no consumer ever hears anything.""")
            .isEmpty();
    }

    /** And a relay with no table is a service wired to publish it cannot record. */
    @Test
    void everyRelayHasATableToDrain() throws IOException {
        Set<String> orphanedRelays = withRelay().stream()
            .filter(service -> !withTableQuietly().contains(service))
            .collect(Collectors.toCollection(TreeSet::new));

        assertThat(orphanedRelays)
            .as("these services have a relay and no outbox_events table to poll")
            .isEmpty();
    }

    /**
     * The walk found services on both sides, so neither check above passed
     * over an empty set.
     *
     * Five producers today: catalog, customer-auth, inventory, order and
     * payment. Asserting a floor rather than the exact list, so a sixth
     * producer does not fail a test that has nothing to say about it.
     */
    @Test
    void theWalkFoundTheProducersItDependsOn() throws IOException {
        assertThat(withTable())
            .as("no outbox tables found, so the pairing checks prove nothing")
            .hasSizeGreaterThanOrEqualTo(5);
        assertThat(withRelay())
            .as("no relays found, so the pairing checks prove nothing")
            .hasSizeGreaterThanOrEqualTo(5);
    }

    private static Set<String> withRelayQuietly() {
        try {
            return withRelay();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Set<String> withTableQuietly() {
        try {
            return withTable();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
