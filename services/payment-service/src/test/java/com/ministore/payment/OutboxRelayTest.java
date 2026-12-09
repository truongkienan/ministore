package com.ministore.payment;

import org.awaitility.Awaitility;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.context.TestPropertySource;

import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * payment-service's relay, against a real broker — TASK-159.
 *
 * ---------------------------------------------------------------------------
 * THIS SERVICE HAD NO RELAY TEST, AND THE GAP WAS RECORDED RATHER THAN
 * ASSUMED AWAY.
 * ---------------------------------------------------------------------------
 * Change Log v11.94 noted it when `OutboxPairingTest` was built: catalog,
 * inventory and order each have an `OutboxRelayTest`, all five producers drive
 * the same `AbstractOutboxRelay`, and so "the mechanism is covered" — but
 * **"covered by someone else's test" is the incidental-coverage shape TASK-109
 * and TASK-116 both found**, and TASK-152 then found a whole consumer switched
 * off behind exactly that reasoning.
 *
 * What a sibling service's test cannot prove is that THIS service's relay bean
 * exists, is scheduled, and is pointed at a broker — three things that are all
 * per service: the `@ConditionalOnProperty` default leaving the relay on, a
 * `KafkaTemplate` that can reach a broker, and `@Scheduled` actually being
 * processed.
 *
 * ---------------------------------------------------------------------------
 * `@EnableScheduling` IS NOT WHAT MAKES THIS WORK, AND A PROBE PROVED IT.
 * ---------------------------------------------------------------------------
 * This class first claimed it was, because `KafkaConfig`'s own javadoc says so:
 * "@EnableScheduling is what makes the outbox relay run. Without it the relay
 * bean exists, is injected, and never fires." That is the failure mode v11.94
 * calls "silently inert", and it is the obvious thing for this test to be
 * protecting.
 *
 * **Commenting out that annotation — its only occurrence in this service, and
 * it appears nowhere in `common` — leaves both tests below GREEN.** Measured
 * twice. So something else registers the scheduling post-processor under Boot
 * 4, and the comment in `KafkaConfig` is either stale or was never true here.
 *
 * The claim is left in `KafkaConfig` rather than edited, because "this
 * annotation is unnecessary" is not a conclusion a probe on one service
 * supports — removing it from five services is its own change with its own
 * verification. What is recorded is the measurement: **this test does not
 * protect `@EnableScheduling`, whatever that annotation's comment says.** It
 * protects the relay reaching a broker, which is the part that was untested.
 *
 * ---------------------------------------------------------------------------
 * A ROW INSERTED DIRECTLY, NOT A PAYMENT PUT THROUGH THE SERVICE.
 * ---------------------------------------------------------------------------
 * The same choice order-service's equivalent makes. This is a test of the
 * RELAY — does an unpublished row reach Kafka and get stamped — and driving it
 * through `PaymentEventPublisher` would couple it to the payment flow, which
 * `CashOnDeliveryTest` and `PaymentEventTest` already cover at the row level.
 *
 * `payment-events` is declared here rather than relying on auto-creation,
 * because production runs `auto.create.topics.enable=false` and a test that
 * depends on auto-creation proves less than it appears to.
 */
@EmbeddedKafka(partitions = 6, topics = "payment-events")
@TestPropertySource(properties = {
    "ministore.outbox.relay.enabled=true",
    "ministore.outbox.poll-interval-ms=200",
    "spring.kafka.bootstrap-servers=${spring.embedded.kafka.brokers}"
})
@DisplayName("payment-service's outbox relay")
class OutboxRelayTest extends AbstractIntegrationTest {

    /**
     * The row is published and stamped.
     *
     * `published_at` going from null to set is the whole contract: the relay
     * polls on the partial index `(created_at) WHERE published_at IS NULL`, so
     * a row that is sent but not stamped is republished forever, and a row
     * stamped but not sent is lost silently.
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
                    forever means the relay is not running at all, and nothing \
                    else in this module would notice - every other test here \
                    points at a dead broker on purpose.""")
                .isNotNull());
    }

    /**
     * And a published row is not sent again.
     *
     * The stamp is what makes the relay's at-least-once delivery bounded. If
     * the query ignored `published_at` every poll would resend every row ever
     * written, which looks like working and floods the topic.
     */
    @Test
    @DisplayName("does not send a row it has already published")
    void aPublishedRowIsNotSentAgain() {
        UUID eventId = insertPendingEvent();

        Awaitility.await()
            .atMost(Duration.ofSeconds(20))
            .pollInterval(Duration.ofMillis(200))
            .untilAsserted(() -> assertThat(publishedAt(eventId)).isNotNull());

        Object first = publishedAt(eventId);

        // Several poll intervals, so a relay that re-sent would have done so.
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

    /**
     * A PaymentSucceeded row, shaped as kafka-events.md documents it.
     *
     * `aggregate_type` is `PAYMENT`, upper case — v11.81 records writing
     * `"Payment"` here while extracting the shared publisher, which is the
     * exact drift that constant exists to prevent, and `CashOnDeliveryTest` was
     * the only thing watching.
     */
    private UUID insertPendingEvent() {
        UUID id = UUID.randomUUID();
        jdbc.update("""
            INSERT INTO outbox_events (id, aggregate_type, aggregate_id, event_type, payload)
            VALUES (?, 'PAYMENT', ?, 'PaymentSucceeded', ?::jsonb)
            """,
            id, UUID.randomUUID(),
            """
            {"paymentId":"33333333-3333-3333-3333-333333333333",
             "orderId":"11111111-1111-1111-1111-111111111111",
             "orderNumber":"MS-20260101-0001",
             "customerId":"22222222-2222-2222-2222-222222222222",
             "method":"COD","amount":"251.0000","currency":"VND",
             "providerReference":null,"capturedAt":"2026-01-01T00:00:00Z"}
            """);
        return id;
    }
}
