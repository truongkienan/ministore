package com.ministore.catalog;

import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * That catalog's Kafka configuration is nested where Spring Boot reads it —
 * TASK-201.
 *
 * THE DEFECT THIS GUARDS WAS TWO SPACES OF INDENTATION. The entire `kafka:`
 * block sat under `management:` rather than `spring:` from TASK-068 until now.
 * `management.kafka.*` is not a namespace Spring Boot knows, so every line of
 * it was inert: KAFKA_BOOTSTRAP_SERVERS ignored, and the producer publishing
 * with the client defaults of acks=1, no retries and no idempotence instead of
 * the durability the block asks for.
 *
 * It worked locally by coincidence, because the development broker happens to
 * listen on the default localhost:9092. It would have failed in Phase 17, where
 * Kafka is a service name — and the symptom would have been a relay that cannot
 * publish, with configuration that looks correct until you notice the
 * indentation.
 *
 * PARSES THE PRODUCTION FILE rather than asserting bound values, and the first
 * draft of this test got that wrong. `src/test/resources/application.yml`
 * SHADOWS `src/main/resources/application.yml` — same filename, test classpath
 * first — so the production file is never loaded during a test and an injected
 * KafkaProperties reflects only the test config. Asserting `acks` through the
 * Spring Environment therefore failed with null no matter how the production
 * file was nested, which makes it worse than no test: it fails for a reason
 * unrelated to the defect.
 *
 * Parsing is also how the defect was originally found. Catalog resolved
 * `management.kafka=True` while the other three services resolved
 * `spring.kafka=True`; reading does not reliably catch two spaces.
 *
 * Surefire runs with the module directory as its working directory, so the path
 * resolves without a classpath lookup the test resources could shadow.
 */
class KafkaProducerConfigTest {

    private static Map<String, Object> productionConfig() throws Exception {
        try (var in = Files.newInputStream(Path.of("src/main/resources/application.yml"))) {
            return new Yaml().load(in);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> section(Map<String, Object> parent, String key) {
        Object value = parent.get(key);
        return value instanceof Map ? (Map<String, Object>) value : Map.of();
    }

    /** THE assertion this file exists for. */
    @Test
    void theKafkaBlockIsUnderSpringAndNotUnderManagement() throws Exception {
        Map<String, Object> root = productionConfig();

        assertThat(section(root, "spring"))
            .as("spring.kafka — if absent, the kafka block is not binding at all")
            .containsKey("kafka");

        assertThat(section(root, "management"))
            .as("management.kafka is not a namespace Spring Boot reads; a kafka "
                + "block here is inert and was for three phases")
            .doesNotContainKey("kafka");
    }

    /**
     * acks=all is the durability guarantee the outbox relay depends on. The
     * client default is acks=1, which acknowledges on the leader alone and can
     * lose a published event to a leader failover — silently, since the relay
     * has already marked the row published.
     */
    @Test
    void theProducerRequiresAllReplicasToAcknowledgeAndRetries() throws Exception {
        Map<String, Object> producer =
            section(section(section(productionConfig(), "spring"), "kafka"), "producer");

        assertThat(producer).containsEntry("acks", "all");
        assertThat(producer).containsEntry("retries", 3);
    }

    /**
     * Idempotence is what stops a retry producing a duplicate event, and it
     * pairs with acks=all: retries without it turn a transient failure into two
     * ProductCreated events for one product.
     */
    @Test
    void theProducerIsIdempotentAndBoundsInFlightRequests() throws Exception {
        Map<String, Object> properties = section(
            section(section(section(productionConfig(), "spring"), "kafka"), "producer"),
            "properties");

        assertThat(properties).containsEntry("enable.idempotence", true);
        assertThat(properties).containsEntry("max.in.flight.requests.per.connection", 5);
    }

    /**
     * And the bootstrap address still comes from the environment, which is the
     * other half of what the mis-nesting broke: Phase 17 supplies a service
     * name, not localhost.
     */
    @Test
    void theBootstrapAddressComesFromTheEnvironment() throws Exception {
        Map<String, Object> kafka = section(section(productionConfig(), "spring"), "kafka");

        assertThat(String.valueOf(kafka.get("bootstrap-servers")))
            .contains("KAFKA_BOOTSTRAP_SERVERS");
    }
}
