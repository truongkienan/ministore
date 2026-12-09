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
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every producer is tested against a real broker — TASK-159.
 *
 * ---------------------------------------------------------------------------
 * "COVERED BY SOMEONE ELSE'S TEST" IS THE SHAPE THIS PROJECT KEEPS FINDING.
 * ---------------------------------------------------------------------------
 * All five producers drive the same `AbstractOutboxRelay`, so for a long time
 * three `OutboxRelayTest`s looked like enough: the mechanism was covered.
 * Change Log v11.94 recorded the two services without one rather than assuming
 * them away, and it was right to — TASK-152 then found an entire consumer
 * switched off behind exactly that reasoning, behind 252 passing tests.
 *
 * What a sibling service's test cannot prove is that THIS service's relay bean
 * exists, is scheduled, and reaches a broker — the `@ConditionalOnProperty`
 * default, a usable `KafkaTemplate` and `@Scheduled` being processed are all
 * per service.
 *
 * NOT `@EnableScheduling` specifically, which TASK-159 probed and found is NOT
 * load-bearing: commenting it out of payment-service — its only occurrence
 * there, and absent from `common` — left that service's relay tests green.
 * `KafkaConfig`'s javadoc says the opposite in five services. Recorded rather
 * than acted on, because "the annotation is unnecessary" is not a conclusion
 * one service's probe supports.
 *
 * ---------------------------------------------------------------------------
 * AND THE TEST DEPENDENCY IS PER SERVICE, WHICH IS WHY THE GAP PERSISTED.
 * ---------------------------------------------------------------------------
 * `spring-kafka-test` is declared in each service's own pom, not the parent.
 * The three services that had a relay test had the dependency; the two that
 * did not, did not — so adding the test to payment-service failed to compile
 * before it could fail to pass. A missing dependency is a quieter obstacle
 * than a missing test, because nothing lists it.
 *
 * ---------------------------------------------------------------------------
 * THE CONSUMER SIDE IS A KNOWN GAP, LISTED RATHER THAN IMPLIED.
 * ---------------------------------------------------------------------------
 * TASK-154 gave order-service a broker-level consumer test
 * (`EventFlowIntegrationTest`) and six services still have none. They are
 * enumerated in `CONSUMER_GAPS` below, and the list **may only shrink** — the
 * same discipline `ControllerHttpCoverageTest` uses, for the same reason:
 * without it, "add it to the known gaps" becomes how the guard gets silenced.
 *
 * Covering one means deleting its line.
 */
@DisplayName("every producer is tested against a real broker")
class BrokerCoverageTest {

    private static final Path SERVICES = Path.of("..");

    /**
     * Consuming services with no broker-level test, as of TASK-159.
     *
     * Every one of them has consumer tests that call the listener METHOD, which
     * is correct for logic and exercises nothing between the producer and the
     * handler — not the error handler, not the recoverer, not partition
     * assignment, and not `autoStartup`. order-service was in this list until
     * TASK-154.
     *
     * THIS LIST MAY ONLY SHRINK. `theKnownGapListOnlyShrinks` enforces it.
     */
    private static final Set<String> CONSUMER_GAPS = Set.of(
        "cart-service",
        "customer-service",
        "internal-identity-service",
        "inventory-service",
        "notification-service",
        "payment-service");

    /** The size of CONSUMER_GAPS when TASK-159 wrote it down. */
    private static final int GAPS_AT_TASK_159 = 6;

    private static List<Path> services() throws IOException {
        try (Stream<Path> children = Files.list(SERVICES)) {
            return children
                .filter(Files::isDirectory)
                .filter(p -> !Set.of("common", "contracts").contains(p.getFileName().toString()))
                .sorted()
                .toList();
        }
    }

    private static boolean anyFileContains(Path dir, String needle, String nameEndsWith)
        throws IOException {
        if (!Files.isDirectory(dir)) {
            return false;
        }
        try (Stream<Path> tree = Files.walk(dir)) {
            return tree
                .filter(Files::isRegularFile)
                .filter(p -> p.toString().endsWith(nameEndsWith))
                .anyMatch(p -> {
                    try {
                        return Files.readString(p).contains(needle);
                    } catch (IOException e) {
                        throw new IllegalStateException(p.toString(), e);
                    }
                });
        }
    }

    /** Services whose migrations create `outbox_events`. */
    private static Set<String> producers() throws IOException {
        Set<String> found = new TreeSet<>();
        for (Path service : services()) {
            if (anyFileContains(service.resolve("src/main/resources/db/migration"),
                "CREATE TABLE outbox_events", ".sql")) {
                found.add(service.getFileName().toString());
            }
        }
        return found;
    }

    /** Services declaring at least one `@KafkaListener`. */
    private static Set<String> consumers() throws IOException {
        Set<String> found = new TreeSet<>();
        for (Path service : services()) {
            if (anyFileContains(service.resolve("src/main/java"), "@KafkaListener", ".java")) {
                found.add(service.getFileName().toString());
            }
        }
        return found;
    }

    /** Services with a test that starts a real broker. */
    private static Set<String> withBrokerTest() throws IOException {
        Set<String> found = new TreeSet<>();
        for (Path service : services()) {
            Path test = service.resolve("src/test");
            if (anyFileContains(test, "@EmbeddedKafka", ".java")
                || anyFileContains(test, "KafkaContainer", ".java")) {
                found.add(service.getFileName().toString());
            }
        }
        return found;
    }

    /**
     * EVERY PRODUCER HAS A TEST THAT PUBLISHES TO A REAL BROKER.
     *
     * Failing here means a service writes outbox rows and nothing in its own
     * module ever watches them leave. The relay is shared, so the code is
     * probably fine — and that is exactly the reasoning that left two services
     * uncovered for five phases.
     */
    @Test
    void everyProducerHasABrokerLevelTest() throws IOException {
        Set<String> covered = withBrokerTest();

        List<String> uncovered = producers().stream()
            .filter(service -> !covered.contains(service))
            .toList();

        assertThat(uncovered)
            .as("""
                These services write to outbox_events and no test in their own \
                module starts a broker. The relay is shared, so "the mechanism \
                is covered" is true and insufficient: @EnableScheduling, the \
                @ConditionalOnProperty default and a reachable KafkaTemplate are \
                per service, and a missing one makes the relay silently inert. \
                Note that spring-kafka-test is also declared per service.""")
            .isEmpty();
    }

    /**
     * The known consumer gaps are real gaps — no service is listed that has
     * since been covered.
     *
     * A stale entry is worse than none: it says a gap exists where the work has
     * been done, so the next person skips it.
     */
    @Test
    void theKnownGapsAreStillGaps() throws IOException {
        Set<String> covered = withBrokerTest();
        Set<String> consumers = consumers();

        List<String> stale = new ArrayList<>();
        for (String service : new TreeSet<>(CONSUMER_GAPS)) {
            if (!consumers.contains(service)) {
                stale.add(service + " is listed as a consumer gap and has no @KafkaListener");
            }
        }

        assertThat(stale)
            .as("CONSUMER_GAPS names a service that does not consume anything")
            .isEmpty();

        /*
         * Deliberately NOT asserting that a listed service has no broker test.
         * payment-service now has one - its OutboxRelayTest, added by this task
         * - while its CONSUMER side is still untested at broker level. The two
         * are different claims and conflating them is how a gap list starts
         * lying. The shrink check below is what keeps this honest.
         */
        assertThat(covered)
            .as("at least the services with a broker test are known")
            .isNotEmpty();
    }

    /**
     * THE GAP LIST MAY ONLY SHRINK.
     *
     * Without this, the natural response to a failing coverage test is to add a
     * line to the list, which converts the guard into documentation of its own
     * defeat. `ControllerHttpCoverageTest` carries the same assertion and the
     * same reasoning.
     */
    @Test
    void theKnownGapListOnlyShrinks() {
        assertThat(CONSUMER_GAPS)
            .as("""
                CONSUMER_GAPS grew. A new consuming service needs a broker-level \
                test, not a new line here - every consumer test in this project \
                calls the listener METHOD, which cannot see the error handler, \
                the recoverer, partition assignment or autoStartup. TASK-152's \
                switched-off consumer is what that costs.""")
            .hasSizeLessThanOrEqualTo(GAPS_AT_TASK_159);
    }

    /** The scans found both sides, so nothing above passed over an empty set. */
    @Test
    void theScansFoundTheirInput() throws IOException {
        assertThat(producers())
            .as("no outbox producers found, so the coverage check proves nothing")
            .hasSizeGreaterThanOrEqualTo(5);
        assertThat(consumers())
            .as("no consumers found, so the gap list cannot be validated")
            .hasSizeGreaterThanOrEqualTo(7);
    }
}
