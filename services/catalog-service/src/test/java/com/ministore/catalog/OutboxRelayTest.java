package com.ministore.catalog;

import com.ministore.catalog.service.ProductService;
import com.ministore.catalog.web.dto.CreateProductRequest;
import com.ministore.catalog.web.dto.VariantRequest;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.context.TestPropertySource;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The relay, with an in-process broker. A Kafka container would add twenty
 * seconds to a suite that runs on every push; an embedded KRaft broker starts in
 * about one.
 *
 * This is the only class that turns the relay on, which is why the property is
 * overridden here rather than in the shared test yml.
 */
@EmbeddedKafka(partitions = 3, topics = "product-events")
@TestPropertySource(properties = {
    "ministore.outbox.relay.enabled=true",
    "ministore.outbox.poll-interval-ms=200",
    "spring.kafka.bootstrap-servers=${spring.embedded.kafka.brokers}"
})
class OutboxRelayTest extends AbstractIntegrationTest {

    @Autowired
    ProductService products;

    @Test
    void theRelayPublishesAndStampsPublishedAt() {
        products.create(new CreateProductRequest("Relayed", "relayed", null, "kg",
            List.of(new VariantRequest("REL-1", null, new BigDecimal("5000"),
                "VND", null, null, true))));

        Awaitility.await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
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
            VALUES (gen_random_uuid(), 'Product', gen_random_uuid(), 'ProductUpdated',
                    '{"productId":"00000000-0000-0000-0000-000000000001","variants":[]}'::jsonb)
            """);

        Awaitility.await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
            Integer unpublished = jdbc.queryForObject(
                "SELECT count(*) FROM outbox_events WHERE published_at IS NULL", Integer.class);
            assertThat(unpublished).isZero();
        });
    }
}
