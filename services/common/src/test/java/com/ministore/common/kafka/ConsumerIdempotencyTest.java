package com.ministore.common.kafka;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every Kafka consumer is idempotent, and the mechanism is named — TASK-149.
 *
 * ---------------------------------------------------------------------------
 * KAFKA IS AT-LEAST-ONCE, SO THIS IS NOT A PRECAUTION.
 * ---------------------------------------------------------------------------
 * A rebalance, a slow consumer, a redeployment mid-poll: all redeliver. Every
 * listener in this project will see the same message twice, and the question
 * is only whether the second delivery does anything.
 *
 * An audit for TASK-149 found all nine already safe, by FOUR different
 * mechanisms — unique index, idempotency key, saga step ledger, and operations
 * that are idempotent by nature — which is itself the point. There is no single pattern to look
 * for, so "is this consumer idempotent?" cannot be answered by grepping for
 * one thing. It has to be answered per listener, and recorded.
 *
 * ---------------------------------------------------------------------------
 * THIS IS A REGISTRY, NOT A BEHAVIOURAL TEST.
 * ---------------------------------------------------------------------------
 * It cannot prove a consumer is idempotent; the per-service tests do that —
 * `aRedeliveredEventProducesNoSecondNotification`,
 * `aRedeliveredOrderDeliveredCapturesOnce`, and their equivalents. What this
 * catches is the thing none of those can: **a TENTH listener appearing with
 * nobody having thought about redelivery at all.**
 *
 * That is the same job `ControllerHttpCoverageTest` does for HTTP contracts
 * and `OutboxPairingTest` does for the publish side. A new `@KafkaListener`
 * is a handful of lines and reviews easily; the question it silently answers
 * "no" to is this one.
 *
 * **The list may only shrink or be amended deliberately.** Adding a listener
 * means adding a line here that says how redelivery is handled — and if the
 * honest answer is "it is not", that line cannot be written.
 */
@DisplayName("every Kafka consumer is idempotent, and says how")
class ConsumerIdempotencyTest {

    /**
     * Every `@KafkaListener` in the project, and what makes its second
     * delivery harmless.
     *
     * Keyed by `service/File.java`. The value is for a human reading a
     * failure, and is deliberately specific: "it is idempotent" would tell
     * the next person nothing.
     */
    private static final Map<String, String> MECHANISMS = Map.of(
        "cart-service/OrderEventListener.java",
        "NATURALLY IDEMPOTENT: clearing a cart is a Redis DELETE, and deleting "
            + "a missing key is a no-op",

        "customer-service/CustomerEventListener.java",
        "NATURALLY IDEMPOTENT: createIfAbsent, which is the guard in the method name",

        "internal-identity-service/AuditEventListener.java",
        "UNIQUE INDEX uq_audit_logs_source_event on the Kafka event id",

        "inventory-service/OrderEventListener.java",
        "UNIQUE INDEX on inventory_transactions scoped to reference_type = 'ORDER' (V4)",

        "inventory-service/ProductEventListener.java",
        "NATURALLY IDEMPOTENT: ensureStockRows creates only what is absent, so a "
            + "replay adds nothing",

        "notification-service/DomainEventListener.java",
        "UNIQUE INDEX (sourceEventId, channel) plus a caught DuplicateKeyException",

        "order-service/InventoryEventListener.java",
        "SAGA STEP LEDGER: alreadyRecorded(envelope) against order_saga_steps, whose "
            + "unique constraint uses NULLS NOT DISTINCT so two nulls collide (TASK-096)",

        "order-service/PaymentEventListener.java",
        "SAGA STEP LEDGER: the same alreadyRecorded guard on order_saga_steps",

        "payment-service/OrderEventListener.java",
        "IDEMPOTENCY KEY derived from the ORDER id, not the event id - TASK-097 found "
            + "the same order arriving under a different eventId");

    private static Path repositoryRoot() {
        return Path.of("").toAbsolutePath().getParent().getParent();
    }

    /** `service/File.java` for every source declaring a `@KafkaListener`. */
    private static TreeSet<String> listenersInTheCode() throws IOException {
        TreeSet<String> found = new TreeSet<>();

        try (Stream<Path> tree = Files.walk(repositoryRoot().resolve("services"))) {
            List<Path> sources = tree
                .filter(Files::isRegularFile)
                .filter(path -> path.toString().endsWith(".java"))
                .filter(path -> {
                    String p = path.toString().replace('\\', '/');
                    return p.contains("/src/main/") && !p.contains("/target/");
                })
                .toList();

            for (Path source : sources) {
                if (!Files.readString(source).contains("@KafkaListener")) {
                    continue;
                }
                String p = source.toString().replace('\\', '/');
                String service = p.split("/services/")[1].split("/")[0];
                found.add(service + "/" + source.getFileName());
            }
        }
        return found;
    }

    /**
     * A NEW LISTENER MUST SAY HOW IT SURVIVES REDELIVERY.
     *
     * This failing means someone added a `@KafkaListener` without answering
     * the question. The fix is to work out the answer and record it here —
     * not to add the line and move on, because a line that cannot be written
     * honestly is the finding.
     */
    @Test
    void everyListenerIsAccountedFor() throws IOException {
        TreeSet<String> actual = listenersInTheCode();

        List<String> unaccounted = actual.stream()
            .filter(listener -> !MECHANISMS.containsKey(listener))
            .toList();

        assertThat(unaccounted)
            .as("""
                These @KafkaListener classes are not in MECHANISMS, so nobody has \
                recorded how they survive redelivery - and Kafka WILL redeliver. \
                Work out the answer and add a line. If the honest answer is "it \
                does not", that is the defect, not the missing line.""")
            .isEmpty();
    }

    /**
     * And the registry has no entries for listeners that no longer exist.
     *
     * A stale line is worse than none: it asserts that something is handled
     * when the code it described has gone, and the next person reads it as
     * current.
     */
    @Test
    void theRegistryHasNoStaleEntries() throws IOException {
        TreeSet<String> actual = listenersInTheCode();

        List<String> vanished = new ArrayList<>(MECHANISMS.keySet());
        vanished.removeAll(actual);

        assertThat(vanished)
            .as("these entries name listeners that no longer exist; a stale line "
                + "claims something is handled when the code has gone")
            .isEmpty();
    }

    /** The walk found listeners, so neither check above passed vacuously. */
    @Test
    void theWalkActuallyFoundListeners() throws IOException {
        assertThat(listenersInTheCode())
            .as("no @KafkaListener was found at all, so this registry proves nothing")
            .hasSizeGreaterThanOrEqualTo(9);
    }
}
