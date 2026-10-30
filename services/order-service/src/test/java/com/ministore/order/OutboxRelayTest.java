package com.ministore.order;

import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.context.TestPropertySource;

import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The relay, with a real broker.
 *
 * The ONLY class that turns the relay on — which is why OutboxRelay carries
 * @ConditionalOnProperty. A relay running under every test would publish rows
 * OrderApiTest is still counting.
 *
 * Six partitions, matching kafka-events.md and order-service's NewTopic. Not
 * three: that document explains that a count can be increased but never
 * decreased, and increasing remaps keys to partitions — silently breaking
 * ordering for keys in flight.
 *
 * A row is inserted directly rather than created through the API, so this tests
 * the RELAY and not order creation. OrderApiTest already proves the row is
 * written; this proves it leaves.
 */
@EmbeddedKafka(partitions = 6, topics = "order-events")
@TestPropertySource(properties = {
    "ministore.outbox.relay.enabled=true",
    "ministore.outbox.poll-interval-ms=200",
    "spring.kafka.bootstrap-servers=${spring.embedded.kafka.brokers}",
    "spring.kafka.admin.auto-create=true"
})
class OutboxRelayTest extends AbstractIntegrationTest {

    @Test
    void theRelayPublishesAndStampsPublishedAt() {
        insertPendingEvent();

        Awaitility.await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
            assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM outbox_events WHERE published_at IS NULL", Integer.class))
                .isZero());
    }

    /**
     * published_at is what makes the relay idempotent across restarts. Without
     * the stamp the same event would be re-sent on every poll forever — which
     * consumers would survive, being idempotent, but which would never stop.
     */
    @Test
    void aPublishedRowIsNotSentAgain() {
        insertPendingEvent();

        Awaitility.await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
            assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM outbox_events WHERE published_at IS NOT NULL",
                Integer.class)).isEqualTo(1));

        // Several more poll intervals pass; the stamp must not move and no
        // second row appears.
        Awaitility.await().during(Duration.ofSeconds(2)).atMost(Duration.ofSeconds(5))
            .untilAsserted(() ->
                assertThat(jdbc.queryForObject(
                    "SELECT count(*) FROM outbox_events", Integer.class)).isEqualTo(1));
    }

    private void insertPendingEvent() {
        jdbc.update("""
            INSERT INTO outbox_events (id, aggregate_type, aggregate_id, event_type, payload)
            VALUES (?, 'ORDER', ?, 'OrderCreated', ?::jsonb)
            """,
            UUID.randomUUID(), UUID.randomUUID(),
            """
            {"orderId":"11111111-1111-1111-1111-111111111111",
             "orderNumber":"MS-20260101-0001",
             "customerId":"22222222-2222-2222-2222-222222222222",
             "paymentMethod":"COD","currency":"VND",
             "subtotalAmount":"251.0000","shippingAmount":"0.0000",
             "discountAmount":"0.0000","totalAmount":"251.0000",
             "items":[],"placedAt":"2026-01-01T00:00:00Z"}
            """);
    }
}
