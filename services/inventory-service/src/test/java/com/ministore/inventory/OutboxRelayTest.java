package com.ministore.inventory;

import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.context.TestPropertySource;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The only class that talks to a broker, and the only one with the listener
 * containers running — hence the property overrides, which also give it its own
 * Spring context. An embedded KRaft broker starts in about a second where a
 * Kafka container takes twenty, on a suite that runs on every push; the same
 * trade-off catalog recorded.
 *
 * What the other classes cannot prove is here: that @KafkaListener is actually
 * bound to the topic and group, and that the relay really reaches a broker.
 * published_at is stamped only after a SYNCHRONOUS send returns, so a non-null
 * value is broker acknowledgement rather than a hopeful write.
 */
@EmbeddedKafka(
    partitions = 3,
    topics = {"inventory-events", "order-events", "product-events"},
    // Writes the broker list directly into the property the consumer and
    // producer factories read. The ${spring.embedded.kafka.brokers} placeholder
    // is resolved when the property is first read, and the listener containers
    // start DURING context refresh — racing the broker that sets it. The
    // relay's KafkaTemplate is only used afterwards from the scheduler thread,
    // which is why the producer worked and the consumers went to localhost:1.
    bootstrapServersProperty = "spring.kafka.bootstrap-servers")
@TestPropertySource(properties = {
    "ministore.outbox.relay.enabled=true",
    "ministore.outbox.poll-interval-ms=200",
    "spring.kafka.listener.auto-startup=true"
})
class OutboxRelayTest extends AbstractIntegrationTest {

    @Autowired
    KafkaTemplate<String, String> kafka;

    @Autowired
    com.ministore.inventory.event.OrderEventListener listener;

    @Test
    void theRelayPublishesAndStampsPublishedAt() {
        UUID variant = seedStock(100);
        String order = UUID.randomUUID().toString();

        listener.onOrderEvent(orderCreated(order, variant, 10));

        Awaitility.await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            Integer unpublished = jdbc.queryForObject(
                "SELECT count(*) FROM outbox_events WHERE published_at IS NULL", Integer.class);
            assertThat(unpublished).isZero();
        });
    }

    /**
     * Crash recovery: a row committed by something the relay never saw is still
     * picked up, which is what makes "no event lost after commit" true.
     */
    @Test
    void anOrphanedRowIsPickedUpOnTheNextPoll() {
        jdbc.update("""
            INSERT INTO outbox_events (id, aggregate_type, aggregate_id, event_type, payload)
            VALUES (gen_random_uuid(), 'Inventory', gen_random_uuid(), 'InventoryReserved',
                    '{"orderId":"00000000-0000-0000-0000-000000000001","quantity":1}'::jsonb)
            """);

        Awaitility.await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            Integer unpublished = jdbc.queryForObject(
                "SELECT count(*) FROM outbox_events WHERE published_at IS NULL", Integer.class);
            assertThat(unpublished).isZero();
        });
    }

    /**
     * The wiring every other class takes on trust: a real message on
     * order-events reaches the listener through the real consumer group and the
     * real deserializers. Nothing publishes to this topic yet — order-service is
     * Phase 9 — so the message is built against kafka-events.md.
     */
    @Test
    void aMessageOnOrderEventsReachesTheListener() {
        UUID variant = seedStock(100);
        String order = UUID.randomUUID().toString();

        kafka.send("order-events", order, orderCreated(order, variant, 10));

        Awaitility.await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            assertThat(reservedFor(variant)).isEqualTo(10);
            assertThat(movementCount(order, "RESERVE")).isEqualTo(1);
        });
    }

    private String orderCreated(String orderId, UUID variantId, int quantity) {
        return "{\"eventId\":\"" + UUID.randomUUID() + "\","
            + "\"eventType\":\"OrderCreated\",\"schemaVersion\":1,"
            + "\"occurredAt\":\"2026-10-11T10:00:00.000Z\","
            + "\"aggregateType\":\"Order\",\"aggregateId\":\"" + orderId + "\","
            + "\"correlationId\":\"" + UUID.randomUUID() + "\","
            + "\"payload\":{\"orderId\":\"" + orderId + "\","
            + "\"orderNumber\":\"MS-TEST-0001\",\"currency\":\"VND\",\"items\":["
            + "{\"variantId\":\"" + variantId + "\",\"quantity\":" + quantity + "}],"
            + "\"placedAt\":\"2026-10-11T10:00:00.000Z\"}}";
    }
}
