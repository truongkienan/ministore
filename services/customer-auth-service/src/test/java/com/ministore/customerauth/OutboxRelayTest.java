package com.ministore.customerauth;

import org.awaitility.Awaitility;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.context.TestPropertySource;

import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * customer-auth-service's relay, against a real broker — TASK-159.
 *
 * ---------------------------------------------------------------------------
 * THE SECOND OF THE TWO PRODUCERS THAT HAD NO RELAY TEST.
 * ---------------------------------------------------------------------------
 * Change Log v11.94 recorded both when `OutboxPairingTest` was built: all five
 * producers drive the same `AbstractOutboxRelay`, so "the mechanism is
 * covered" — and **"covered by someone else's test" is the incidental-coverage
 * shape TASK-109 and TASK-116 both found.** TASK-152 then found an entire
 * consumer switched off behind precisely that reasoning, which is why the gap
 * is being closed rather than re-justified.
 *
 * What a sibling's test cannot prove is that THIS service's relay bean exists,
 * is scheduled, and reaches a broker — all three are per service.
 *
 * NOT `@EnableScheduling`, THOUGH, AND THAT IS WORTH STATING. TASK-159 probed
 * it on payment-service: commenting the annotation out left that service's
 * relay tests green, so whatever `KafkaConfig`'s javadoc claims about it
 * ("without it the relay bean exists, is injected, and never fires"), this kind
 * of test does not protect it. What it protects is the relay reaching a broker.
 *
 * ---------------------------------------------------------------------------
 * THIS SERVICE'S EVENT MATTERS MORE THAN MOST.
 * ---------------------------------------------------------------------------
 * `CustomerRegistered` is what creates the customer's profile row in
 * customer-service, and v11.40 records the window it opens: the profile
 * arrives by Kafka **1–2 seconds after registration**, and in that window
 * `POST /me/addresses` returns 404 while `GET /me/addresses` answers `200 []`.
 * A relay that never fired would make that window permanent — a registered
 * shopper with no profile, no addresses, and no error anywhere.
 *
 * ---------------------------------------------------------------------------
 * `"Customer"` — MIXED CASE, AND THAT IS WHAT THE CODE WRITES.
 * ---------------------------------------------------------------------------
 * `CustomerRegistrationService` passes `"Customer"`, where payment-service
 * writes `"PAYMENT"` and order-service `"ORDER"`. The fixture matches the code
 * rather than the convention, because a test that quietly "corrects" a value is
 * asserting what someone wishes were true. v11.81 records the same
 * `aggregate_type` drift being introduced while extracting the constant meant
 * to prevent it; worth a task of its own, not a silent change here.
 */
@EmbeddedKafka(partitions = 3, topics = "customer-events")
@TestPropertySource(properties = {
    "ministore.outbox.relay.enabled=true",
    "ministore.outbox.poll-interval-ms=200",
    "spring.kafka.bootstrap-servers=${spring.embedded.kafka.brokers}"
})
@DisplayName("customer-auth-service's outbox relay")
class OutboxRelayTest extends AbstractIntegrationTest {

    /**
     * The row is published and stamped.
     *
     * `published_at` going from null to set is the whole contract: the relay
     * polls the partial index `(created_at) WHERE published_at IS NULL`, so a
     * row sent but not stamped republishes forever, and a row stamped but not
     * sent is lost in silence.
     */
    @Test
    @DisplayName("publishes an unpublished row and stamps published_at")
    void theRelayPublishesAndStampsPublishedAt() {
        UUID eventId = insertPendingEvent();

        Awaitility.await()
            .atMost(Duration.ofSeconds(20))
            .pollInterval(Duration.ofMillis(200))
            .untilAsserted(() -> assertThat(publishedAt(eventId))
                .as("""
                    The relay must publish this row and stamp published_at. Null \
                    forever means the relay never fired, and no other test in \
                    this module would notice - every other test here points at \
                    a dead broker on purpose.""")
                .isNotNull());
    }

    /** And a published row is not sent again, which is what bounds the delivery. */
    @Test
    @DisplayName("does not send a row it has already published")
    void aPublishedRowIsNotSentAgain() {
        UUID eventId = insertPendingEvent();

        Awaitility.await()
            .atMost(Duration.ofSeconds(20))
            .pollInterval(Duration.ofMillis(200))
            .untilAsserted(() -> assertThat(publishedAt(eventId)).isNotNull());

        Object first = publishedAt(eventId);

        Awaitility.await()
            .pollDelay(Duration.ofSeconds(2))
            .atMost(Duration.ofSeconds(5))
            .untilAsserted(() -> assertThat(publishedAt(eventId))
                .as("the stamp must not move; a moving stamp means the row was resent")
                .isEqualTo(first));
    }

    private Object publishedAt(UUID eventId) {
        return jdbc.queryForMap(
            "SELECT published_at FROM outbox_events WHERE id = ?", eventId)
            .get("published_at");
    }

    /** A CustomerRegistered row, shaped as kafka-events.md documents it. */
    private UUID insertPendingEvent() {
        UUID id = UUID.randomUUID();
        jdbc.update("""
            INSERT INTO outbox_events (id, aggregate_type, aggregate_id, event_type, payload)
            VALUES (?, 'Customer', ?, 'CustomerRegistered', ?::jsonb)
            """,
            id, UUID.randomUUID(),
            """
            {"customerId":"22222222-2222-2222-2222-222222222222",
             "email":"relay@example.invalid",
             "fullName":"Relay Customer",
             "registeredAt":"2026-01-01T00:00:00Z"}
            """);
        return id;
    }
}
