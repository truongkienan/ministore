package com.ministore.common.outbox;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every published event goes through `EventEnvelope` — TASK-147.
 *
 * ---------------------------------------------------------------------------
 * THE ENVELOPE IS UNIVERSAL BY CONSTRUCTION, AND NOTHING WAS ENFORCING IT.
 * ---------------------------------------------------------------------------
 * `AbstractOutboxRelay` is the only place in this project that calls
 * `kafka.send`, and it wraps every row in `EventEnvelope.of(event)`. So the
 * task's expected result — "every published event conforms to the envelope" —
 * was already true when this test was written.
 *
 * It was true by accident of discipline rather than by any check. A service
 * that wrote its own `kafkaTemplate.send(topic, key, json)` would publish a
 * bare payload with no `eventId`, no `eventType` and no `correlationId`, and
 * **nothing would fail**: the producer succeeds, the consumer deserialises
 * what it can, and the fields simply arrive null. notification-service's
 * consumer would log "carries no eventId" and park the message; order-service's
 * saga would see an event it cannot correlate. Both are quiet.
 *
 * ---------------------------------------------------------------------------
 * IT ASSERTS TWO THINGS, AND THE SECOND IS WHY THE FIRST CANNOT ROT.
 * ---------------------------------------------------------------------------
 * 1. No `src/main` class outside `common` calls `kafka.send` or
 *    `kafkaTemplate.send`. The one legitimate caller lives in `common`.
 * 2. Every `OutboxRelay` in a service extends `AbstractOutboxRelay`. A relay
 *    that stopped extending it would satisfy (1) while publishing nothing at
 *    all, which is a different defect with the same silence.
 *
 * Source text rather than reflection, deliberately: `common` cannot see the
 * other modules' classes on its test classpath, and this is the same shape as
 * `RouteCoverageTest` and `ServicePortTest`, which read configuration for the
 * same reason.
 */
@DisplayName("every published event goes through EventEnvelope")
class EnvelopeCoverageTest {

    private static Path repositoryRoot() {
        return Path.of("").toAbsolutePath().getParent().getParent();
    }

    /** Every `src/main` Java file under `services/`, excluding `common` itself. */
    private static List<Path> serviceSources() throws IOException {
        try (Stream<Path> tree = Files.walk(repositoryRoot().resolve("services"))) {
            return tree
                .filter(Files::isRegularFile)
                .filter(path -> path.toString().endsWith(".java"))
                .filter(path -> {
                    String p = path.toString().replace('\\', '/');
                    return p.contains("/src/main/")
                        && !p.contains("/target/")
                        && !p.contains("/services/common/");
                })
                .sorted()
                .toList();
        }
    }

    /**
     * ONLY `common` MAY SEND TO KAFKA.
     *
     * A direct send bypasses the envelope silently — the producer succeeds and
     * the consumer gets a payload with no `eventId` to deduplicate on, no
     * `eventType` to route by and no `correlationId` to trace with.
     */
    @Test
    void noServiceSendsToKafkaDirectly() throws IOException {
        List<String> offenders = new ArrayList<>();

        for (Path source : serviceSources()) {
            String text = Files.readString(source);
            if (text.contains("kafka.send(") || text.contains("kafkaTemplate.send(")) {
                offenders.add(repositoryRoot().relativize(source).toString());
            }
        }

        assertThat(offenders)
            .as("""
                These classes call Kafka directly, which BYPASSES EventEnvelope. \
                The published message would carry no eventId, eventType or \
                correlationId, and nothing would fail: the send succeeds and the \
                consumer reads nulls. Publish through AbstractOutboxRelay instead.""")
            .isEmpty();
    }

    /**
     * AND EVERY RELAY IS STILL A SUBCLASS.
     *
     * Without this, a relay could satisfy the test above by publishing nothing
     * at all — the events would simply stop, and an outbox that never drains
     * looks exactly like a system with no events to send.
     */
    @Test
    void everyServiceRelayExtendsTheSharedOne() throws IOException {
        List<String> relays = new ArrayList<>();
        List<String> detached = new ArrayList<>();

        for (Path source : serviceSources()) {
            if (!source.getFileName().toString().equals("OutboxRelay.java")) {
                continue;
            }
            String name = repositoryRoot().relativize(source).toString();
            relays.add(name);

            if (!Files.readString(source).contains("extends AbstractOutboxRelay")) {
                detached.add(name);
            }
        }

        assertThat(relays)
            .as("no OutboxRelay was found at all, so this check proves nothing")
            .isNotEmpty();

        assertThat(detached)
            .as("""
                These relays do not extend AbstractOutboxRelay, so they do not \
                share its single EventEnvelope-wrapping send. An outbox that \
                never drains is indistinguishable from a system with no events.""")
            .isEmpty();
    }

    /** The envelope still carries every field `kafka-events.md` specifies. */
    @Test
    void theEnvelopeCarriesTheDocumentedFields() {
        List<String> fields = java.util.Arrays.stream(EventEnvelope.class
                .getRecordComponents())
            .map(java.lang.reflect.RecordComponent::getName)
            .toList();

        assertThat(fields)
            .as("kafka-events.md documents exactly these; removing one breaks "
                + "every consumer silently, because the field simply arrives null")
            .containsExactlyInAnyOrder(
                "eventId", "eventType", "schemaVersion", "occurredAt",
                "aggregateType", "aggregateId", "correlationId", "payload");
    }
}
