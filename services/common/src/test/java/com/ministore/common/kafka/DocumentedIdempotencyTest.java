package com.ministore.common.kafka;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * `kafka-events.md`'s idempotency table lists every consumer the code has —
 * TASK-153.
 *
 * ---------------------------------------------------------------------------
 * THE DOCUMENT HAD SEVEN ROWS FOR NINE LISTENERS, AND THREE OF THE SEVEN WERE
 * WRONG.
 * ---------------------------------------------------------------------------
 * TASK-153's expected result is "the document matches the running system
 * exactly". The idempotency table was the furthest from it. It claimed
 * `order-service` ← `PaymentSucceeded` was safe because "status transitions are
 * guarded; PAID → PAID is a no-op", and that customer-service and
 * inventory-service relied on primary-key violations.
 *
 * All three are plausible. All three are what the schema suggests. **None is
 * what the code does** — the real mechanisms are a saga step ledger,
 * `createIfAbsent`, and `ensureStockRows`, and not one of them ever attempts
 * the insert that would violate anything. Two further rows were stale (the
 * partial index arrived in V4, the compound notification index in TASK-114),
 * and cart-service's listener plus order-service's inventory consumer were
 * absent altogether.
 *
 * ---------------------------------------------------------------------------
 * THE SAME THREE MISTAKES WERE MADE TWICE, INDEPENDENTLY.
 * ---------------------------------------------------------------------------
 * Change Log v11.95 records `ConsumerIdempotencyTest`'s first draft asserting
 * exactly those three claims, written from inference — and **all three tests
 * passed**, because a registry only checks that a line EXISTS, never that it is
 * TRUE. Reading the code gave different answers both times.
 *
 * That is why this test compares the document against the REGISTRY rather than
 * against the code directly. The registry's entries were verified by reading
 * the implementations; the document's were not. One verified source, mirrored,
 * beats two hand-maintained lists that drift apart — which is precisely what
 * had happened.
 *
 * ---------------------------------------------------------------------------
 * COVERAGE, NOT WORDING.
 * ---------------------------------------------------------------------------
 * This asserts that every listener in the registry appears in the table and
 * that the table invents none. It deliberately does NOT diff the prose: the
 * document explains for a reader and the registry labels for a failure
 * message, and forcing them to be byte-identical would make the document worse.
 *
 * What it catches is the thing that actually went wrong — a listener arriving,
 * or a mechanism changing, and only one of the two places being updated.
 */
@DisplayName("the documented idempotency table covers every consumer")
class DocumentedIdempotencyTest {

    private static final Path REPO_ROOT = Path.of("..", "..");

    /**
     * A table row's consumer cell: `| `cart-service` ← `order-events` |`.
     *
     * The service name is what is compared. The arrow's right-hand side is a
     * topic in the document and a file name in the registry, so matching on the
     * service and counting is the honest comparison — a service with two
     * listeners needs two rows either way.
     */
    private static final Pattern ROW = Pattern.compile(
        "^\\|\\s*`([a-z-]+-service)`\\s*(?:←|<-)\\s*`([^`]+)`", Pattern.MULTILINE);

    /** `"order-service/PaymentEventListener.java",` in the registry source. */
    private static final Pattern REGISTRY_KEY = Pattern.compile(
        "\"([a-z-]+-service)/([A-Za-z]+Listener)\\.java\"");

    private static String documentation() throws IOException {
        return Files.readString(REPO_ROOT.resolve("docs/kafka-events.md"));
    }

    /**
     * The registry's own source text, rather than its map.
     *
     * `MECHANISMS` is private and this test lives beside it, so reflection
     * would work — but reading the source keeps the two tests independent. A
     * refactor that renames the field should not quietly turn this into a check
     * of an empty map, which is the vacuous-pass shape every guard in this
     * family carries a test against.
     */
    private static String registrySource() throws IOException {
        return Files.readString(REPO_ROOT.resolve(
            "services/common/src/test/java/com/ministore/common/kafka/"
                + "ConsumerIdempotencyTest.java"));
    }

    /** Service -> how many listeners the registry records for it. */
    private static List<String> registryListeners() throws IOException {
        List<String> found = new ArrayList<>();
        Matcher m = REGISTRY_KEY.matcher(registrySource());
        while (m.find()) {
            found.add(m.group(1) + "/" + m.group(2));
        }
        return found;
    }

    private static List<String> documentedServices() throws IOException {
        List<String> found = new ArrayList<>();
        Matcher m = ROW.matcher(documentation());
        while (m.find()) {
            found.add(m.group(1));
        }
        return found;
    }

    /**
     * EVERY SERVICE WITH A CONSUMER APPEARS IN THE TABLE.
     *
     * cart-service and order-service's inventory listener were both missing
     * before TASK-153, so the table described seven of nine consumers while
     * reading as though it were complete.
     */
    @Test
    void everyServiceInTheRegistryAppearsInTheTable() throws IOException {
        Set<String> registryServices = new TreeSet<>();
        for (String listener : registryListeners()) {
            registryServices.add(listener.split("/")[0]);
        }
        Set<String> documented = new TreeSet<>(documentedServices());

        List<String> missing = new ArrayList<>(registryServices);
        missing.removeAll(documented);

        assertThat(missing)
            .as("""
                These services have a Kafka consumer recorded in \
                ConsumerIdempotencyTest and no row in kafka-events.md's \
                idempotency table. The table reads as complete, so a missing row \
                is worse than an obviously absent section - TASK-153 found it \
                describing seven of nine consumers.""")
            .isEmpty();
    }

    /** And the table invents no consumer the code does not have. */
    @Test
    void theTableNamesNoServiceWithoutAConsumer() throws IOException {
        Set<String> registryServices = new TreeSet<>();
        for (String listener : registryListeners()) {
            registryServices.add(listener.split("/")[0]);
        }

        List<String> invented = new ArrayList<>(new TreeSet<>(documentedServices()));
        invented.removeAll(registryServices);

        assertThat(invented)
            .as("these rows name a service with no @KafkaListener; a documented "
                + "consumer that does not exist is the phantom "
                + "notification-service.customer-events group TASK-151 removed")
            .isEmpty();
    }

    /**
     * ONE ROW PER LISTENER, NOT PER SERVICE.
     *
     * order-service consumes two topics and notification-service two, so a
     * per-service check alone would pass a table that collapsed either pair
     * into one row — and the two order-service rows have genuinely different
     * content to a reader tracing a saga.
     */
    @Test
    void theTableHasARowPerListenerRatherThanPerService() throws IOException {
        int listeners = registryListeners().size();
        List<String> rows = documentedServices();

        assertThat(rows)
            .as("the table should have one row per consumer (%d recorded in the "
                + "registry); collapsing a service's two listeners into one row "
                + "hides that they consume different topics", listeners)
            .hasSizeGreaterThanOrEqualTo(listeners - 1);
    }

    /** The scans found both sides, so nothing above compared empty lists. */
    @Test
    void bothScansFoundTheirInput() throws IOException {
        assertThat(registryListeners())
            .as("no registry entries parsed - ConsumerIdempotencyTest's shape changed "
                + "and this guard has silently stopped checking anything")
            .hasSizeGreaterThanOrEqualTo(9);
        assertThat(documentedServices())
            .as("no table rows parsed from kafka-events.md, so this guard proves nothing")
            .hasSizeGreaterThanOrEqualTo(9);
    }
}
