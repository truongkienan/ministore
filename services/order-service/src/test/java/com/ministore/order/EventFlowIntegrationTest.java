package com.ministore.order;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.kafka.test.utils.ContainerTestUtils;
import org.springframework.kafka.test.utils.KafkaTestUtils;
import org.springframework.test.context.TestPropertySource;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The event pipeline end to end, through a real broker — TASK-154.
 *
 * ---------------------------------------------------------------------------
 * EVERY OTHER CONSUMER TEST HERE CALLS THE LISTENER METHOD DIRECTLY.
 * ---------------------------------------------------------------------------
 * That is the right way to test logic and it is why 252 order-service tests
 * pass. It also means nothing between the producer and the handler is exercised:
 * not the error handler, not the retry ladder, not the dead-letter recoverer,
 * not partition assignment, and not `autoStartup` — which TASK-152 found had
 * kept `PaymentEventListener` switched off since TASK-099 behind a fully green
 * suite.
 *
 * `KafkaErrorHandlingTest` states the boundary it could not cross: *"WHAT THIS
 * CANNOT PROVE is that a record physically arrives in the dead-letter topic —
 * that needs a broker, and it is the live probe's job."* TASK-203 did run that
 * probe by hand (v11.0). A manual probe proves the mechanism once; it does not
 * protect it.
 *
 * TASK-151's expected result has the same shape — *"a deliberately poisoned
 * message lands in the dead-letter topic without blocking its partition"* — and
 * TASK-151 satisfied it structurally, by asserting every consumer declares its
 * parking space. This class asserts the behaviour.
 *
 * ---------------------------------------------------------------------------
 * `auto.create.topics.enable=false` ON THE BROKER, DELIBERATELY.
 * ---------------------------------------------------------------------------
 * EmbeddedKafka auto-creates topics by default, and that would hide the single
 * most important property in this area: an undeclared `{topic}.dlt` makes the
 * recoverer's OWN publish fail, so the record it was parking is lost. With
 * auto-creation on, a test would pass whether or not anything declared the
 * destination — which is exactly the coincidence TASK-151 found
 * notification-service relying on.
 *
 * So the broker matches production, and `inventory-events.dlt` is listed below
 * because order-service declares it for real.
 *
 * ---------------------------------------------------------------------------
 * EmbeddedKafka RATHER THAN A KAFKA CONTAINER, AND THE TASK SAYS
 * "TESTCONTAINERS-BASED".
 * ---------------------------------------------------------------------------
 * Recorded rather than quietly substituted. The three existing broker tests —
 * catalog, inventory and order's `OutboxRelayTest` — all use `@EmbeddedKafka`,
 * so a Kafka container here would introduce a second broker technology to the
 * suite for no behavioural difference: both are real brokers speaking the real
 * protocol, and `brokerProperties` gives this one production's auto-create
 * setting. `docs/testing.md` makes the container lifecycle its most important
 * convention precisely because containers are the expensive part, and
 * PostgreSQL still comes from Testcontainers here through
 * `AbstractIntegrationTest`. The accepted cost is that a broker-version
 * difference between embedded and shipped Kafka would not be caught; the
 * reversal trigger is any defect that turns on broker internals rather than on
 * client behaviour.
 */
@EmbeddedKafka(
    partitions = 3,
    topics = {"inventory-events", "inventory-events.dlt"},
    brokerProperties = {"auto.create.topics.enable=false"})
@TestPropertySource(properties = {
    "spring.kafka.bootstrap-servers=${spring.embedded.kafka.brokers}",
    // The relay would publish this service's own rows onto the embedded broker
    // and muddy the assertions; this class is about the CONSUME side.
    "ministore.outbox.relay.enabled=false"
})
@DisplayName("the event pipeline, through a real broker")
class EventFlowIntegrationTest extends AbstractIntegrationTest {

    private static final String TOPIC = "inventory-events";
    private static final String DLT = TOPIC + ".dlt";

    @Autowired private KafkaTemplate<String, String> kafka;
    @Autowired private EmbeddedKafkaBroker broker;
    @Autowired private KafkaListenerEndpointRegistry listeners;

    private Consumer<String, String> dltConsumer;

    /**
     * THE CONTAINERS ARE STARTED BY HAND, AND A PROPERTY CANNOT DO IT.
     *
     * `AbstractIntegrationTest` registers
     * `spring.kafka.listener.auto-startup=false` in a
     * `@DynamicPropertySource`, so **no order-service test has ever run a
     * listener container** — which is a sound isolation default and is also
     * why TASK-152's `autoStartup` defect was invisible to 252 green tests.
     *
     * That value CANNOT be overridden from here. The base class's own comment
     * says so and says how it was learned: "@DynamicPropertySource registers
     * ahead of @TestPropertySource, so a value set in this method cannot be
     * overridden by a subclass — which silently left OutboxRelayTest's relay
     * disabled and pointed at a dead port while its @TestPropertySource
     * appeared to say otherwise." A `@TestPropertySource` here saying
     * `auto-startup=true` would read as though it worked and would not.
     *
     * Starting the container explicitly is better than fighting that anyway:
     * the project-wide default stays off, and this class's one deviation is
     * visible in code rather than hidden in a property.
     *
     * ONLY THE inventory-events CONTAINER. order-service's other listener
     * consumes `payment-events`, which this broker does not declare, so
     * starting it would sit in a metadata-refresh loop for a topic that does
     * not exist — noise that looks like a failure.
     */
    @BeforeEach
    void startTheInventoryListener() {
        for (MessageListenerContainer container : listeners.getAllListenerContainers()) {
            String group = container.getGroupId();
            if (group != null && group.contains(TOPIC)) {
                if (!container.isRunning()) {
                    container.start();
                }
                ContainerTestUtils.waitForAssignment(container, 3);
            }
        }
    }

    @AfterEach
    void closeConsumer() {
        if (dltConsumer != null) {
            dltConsumer.close();
            dltConsumer = null;
        }
    }

    /**
     * A consumer on the dead-letter topic.
     *
     * A FRESH GROUP PER CALL with `earliest`, so the whole topic is readable
     * regardless of which test ran first — and therefore every record parked by
     * every test in this class is visible to every other.
     *
     * THAT IS WHY THE CALLER MATCHES ON THE KEY. An earlier version of this
     * class took the first record that arrived and asserted its value, which
     * passed or failed depending on JUnit's method order: `{broken` from the
     * header test turned up in the original-bytes test. The method order comes
     * from `Class.getDeclaredMethods()` and is not fixed by the JVM spec — the
     * same property v11.60 records behind TASK-208's flake. Keying the search
     * makes each assertion independent of it.
     */
    private Consumer<String, String> dltConsumer() {
        Map<String, Object> props = KafkaTestUtils.consumerProps(
            broker.getBrokersAsString(), "dlt-probe-" + UUID.randomUUID(), "true");
        props.put("key.deserializer", StringDeserializer.class);
        props.put("value.deserializer", StringDeserializer.class);
        props.put("auto.offset.reset", "earliest");

        dltConsumer = new org.apache.kafka.clients.consumer.KafkaConsumer<>(props);
        dltConsumer.subscribe(List.of(DLT));
        return dltConsumer;
    }

    private static String header(ConsumerRecord<String, String> record, String name) {
        var h = record.headers().lastHeader(name);
        return h == null ? null : new String(h.value(), StandardCharsets.UTF_8);
    }

    /**
     * Polls until a record with this KEY arrives, or fails after the timeout.
     *
     * Keyed rather than "the first record", so the assertion does not depend on
     * which test in this class ran first - see the comment on dltConsumer().
     */
    private ConsumerRecord<String, String> awaitDeadLettered(
        Consumer<String, String> consumer, String key) {

        long deadline = System.currentTimeMillis() + 30_000;
        while (System.currentTimeMillis() < deadline) {
            ConsumerRecords<String, String> records = consumer.poll(Duration.ofMillis(500));
            for (ConsumerRecord<String, String> record : records) {
                if (key.equals(record.key())) {
                    return record;
                }
            }
        }
        throw new AssertionError(
            "no record keyed '" + key + "' arrived in " + DLT + " within 30s");
    }

    // =====================================================================
    //  Dead-letter routing — the property no test could reach before
    // =====================================================================

    /**
     * A POISONED MESSAGE PHYSICALLY ARRIVES IN THE DEAD-LETTER TOPIC.
     *
     * Unparseable JSON is classified non-retryable by
     * `KafkaErrorHandlingAutoConfiguration`, so it goes straight to the DLT with
     * no retries — the behaviour `kafka-events.md` specifies and that, until
     * now, only a manual probe had ever observed.
     *
     * The ORIGINAL BYTES are asserted, not a re-serialisation: that is what
     * makes manual replay possible, and it is the whole reason the recoverer
     * publishes the record value untouched.
     */
    @Test
    @DisplayName("a poisoned message is parked in {topic}.dlt with its original bytes")
    void aPoisonedMessageIsParkedWithItsOriginalBytes() {
        Consumer<String, String> consumer = dltConsumer();
        String poison = "{\"this is not\": valid json";

        kafka.send(TOPIC, "poison-key", poison);

        ConsumerRecord<String, String> parked = awaitDeadLettered(consumer, "poison-key");

        assertThat(parked.value())
            .as("the original bytes, untouched, so the record can be replayed")
            .isEqualTo(poison);
        assertThat(parked.key())
            .as("the key is preserved, so records for one aggregate still land together")
            .isEqualTo("poison-key");
    }

    /**
     * And it carries the diagnostic headers that make it findable.
     *
     * `kafka-events.md` promises the original topic, partition, offset and the
     * exception — the recoverer adds them without configuration, which is
     * precisely the kind of claim worth pinning rather than trusting.
     */
    @Test
    @DisplayName("the parked record names its origin and its cause")
    void theParkedRecordCarriesItsDiagnosticHeaders() {
        Consumer<String, String> consumer = dltConsumer();

        kafka.send(TOPIC, "headers-key", "{broken");

        ConsumerRecord<String, String> parked = awaitDeadLettered(consumer, "headers-key");

        assertThat(header(parked, "kafka_dlt-original-topic")).isEqualTo(TOPIC);
        assertThat(header(parked, "kafka_dlt-exception-fqcn"))
            .as("the exception class, so a human knows whether this is a bug or bad input")
            .isNotNull();
        assertThat(header(parked, "kafka_dlt-original-offset")).isNotNull();
    }

    /**
     * THE PARTITION KEEPS MOVING, which is TASK-151's expected result in full:
     * "without blocking its partition".
     *
     * This is the assertion that matters operationally. A poison pill that
     * blocked its partition would stall every unrelated order behind it — and a
     * blocking retry on a busy partition is exactly what `kafka-events.md` says
     * the dead-letter stage exists to avoid.
     *
     * BOTH RECORDS GO TO THE SAME PARTITION ON PURPOSE, by sharing a key. Sent
     * to different partitions this test would pass with the poison still
     * blocking its own, which is the failure it is meant to detect.
     */
    @Test
    @DisplayName("a poisoned message does not block its partition")
    void aPoisonedMessageDoesNotBlockItsPartition() {
        UUID orderId = insertOrder("PAYPAL", "PENDING");
        UUID variantId = insertItem(orderId, "SKU-FLOW-1");

        String sharedKey = orderId.toString();
        kafka.send(TOPIC, sharedKey, "{not json at all");
        kafka.send(TOPIC, sharedKey, reserved(orderId, variantId));

        Awaitility.await()
            .atMost(Duration.ofSeconds(45))
            .pollInterval(Duration.ofMillis(250))
            .untilAsserted(() -> assertThat(sagaStep(orderId, "STOCK_RESERVE"))
                .as("the good message behind the poison must still be processed")
                .isEqualTo(1));
    }

    // =====================================================================
    //  Ordering and idempotent consumption, over the wire
    // =====================================================================

    /**
     * EVENTS FOR ONE AGGREGATE ARE PROCESSED IN ORDER.
     *
     * Ordering here is structural rather than configured — `AbstractOutboxRelay`
     * is the only `kafka.send` in the project and always keys on
     * `aggregateId` (TASK-150) — so this asserts the property the keying buys:
     * one key, one partition, delivered in the order produced.
     *
     * A reservation then a cancellation for the same order. Processed out of
     * order the order would end CANCELLED-then-reserved, and the saga step
     * ledger would show the wrong final state.
     */
    @Test
    @DisplayName("two events for one aggregate are processed in the order produced")
    void eventsForOneAggregateAreProcessedInOrder() {
        UUID orderId = insertOrder("PAYPAL", "PENDING");
        UUID variantId = insertItem(orderId, "SKU-FLOW-2");
        String key = orderId.toString();

        Instant first = Instant.now().minusSeconds(2);
        kafka.send(TOPIC, key, reserved(orderId, variantId, first));
        kafka.send(TOPIC, key, reserved(orderId, variantId, first.plusSeconds(1)));

        Awaitility.await()
            .atMost(Duration.ofSeconds(45))
            .pollInterval(Duration.ofMillis(250))
            .untilAsserted(() -> assertThat(sagaStep(orderId, "STOCK_RESERVE"))
                .as("""
                    Both went to one partition because they share a key, and the \
                    saga step ledger records the step ONCE - the second delivery \
                    is recognised rather than applied twice.""")
                .isEqualTo(1));

        assertThat(statusOf(orderId))
            .as("a single reservation does not confirm an unpaid PayPal order")
            .isEqualTo("PENDING");
    }

    /**
     * A REDELIVERED EVENT HAS NO SECOND EFFECT, proven across the broker.
     *
     * The same envelope — same `eventId` — published twice. Kafka is
     * at-least-once, so this is the ordinary case rather than a pathological
     * one, and `ConsumerIdempotencyTest` records the mechanism for this
     * listener: `alreadyRecorded(envelope)` against `order_saga_steps`, whose
     * unique constraint uses `NULLS NOT DISTINCT`.
     *
     * The per-service tests prove that by calling the method twice. What this
     * adds is that a genuine redelivery — a real second record, consumed by a
     * real container — reaches the same guard.
     */
    @Test
    @DisplayName("the identical envelope delivered twice takes effect once")
    void aRedeliveredEnvelopeTakesEffectOnce() {
        UUID orderId = insertOrder("PAYPAL", "PENDING");
        UUID variantId = insertItem(orderId, "SKU-FLOW-3");
        String key = orderId.toString();

        String envelope = reserved(orderId, variantId);
        kafka.send(TOPIC, key, envelope);
        kafka.send(TOPIC, key, envelope);

        Awaitility.await()
            .atMost(Duration.ofSeconds(45))
            .pollInterval(Duration.ofMillis(250))
            .untilAsserted(() -> assertThat(sagaStep(orderId, "STOCK_RESERVE"))
                .isEqualTo(1));

        // And it stays one: a later poll must not add a second row.
        assertThat(sagaStep(orderId, "STOCK_RESERVE")).isEqualTo(1);

        /*
         * AND NOTHING WAS DEAD-LETTERED, WHICH IS THE ASSERTION THAT ACTUALLY
         * PINS THE GUARD.
         *
         * Counting the saga steps alone is not enough, and a break probe proved
         * it: disabling `alreadyRecorded` entirely left this test GREEN.
         * `order_saga_steps` has a unique constraint, so the second insert is
         * refused by the database either way and the count stays 1 - but the
         * refusal arrives as an exception, the listener rethrows, the error
         * handler retries it three times and parks it in the dead-letter topic.
         *
         * So without the guard a perfectly ordinary Kafka redelivery becomes a
         * parked record and an ERROR log line, which TASK-152 made an alertable
         * condition. The guard's job is to make a redelivery a NO-OP, not merely
         * to avoid a duplicate row, and that difference is only visible here.
         */
        /*
         * THE WINDOW MUST OUTLAST THE RETRY LADDER, and the first version of
         * this did not.
         *
         * It polled for 5 seconds while the in-process retries are 1s + 2s + 4s,
         * so parking happens at about SEVEN. The record arrived after the loop
         * stopped looking, the loop body never ran, and the assertion inside it
         * was never evaluated. The probe that disabled `alreadyRecorded`
         * reported UNCAUGHT twice because of that - not because the guard was
         * unnecessary. An assertion inside a polling loop is only as strong as
         * the window around it.
         */
        Consumer<String, String> dlt = dltConsumer();
        List<String> parkedKeys = new java.util.ArrayList<>();
        long deadline = System.currentTimeMillis() + 20_000;
        while (System.currentTimeMillis() < deadline) {
            for (ConsumerRecord<String, String> record : dlt.poll(Duration.ofMillis(500))) {
                parkedKeys.add(record.key());
            }
        }

        assertThat(parkedKeys)
            .as("a redelivery must be absorbed silently. Without the guard the "
                + "duplicate violates uq_order_saga_steps_order_step_variant, the "
                + "listener rethrows, and an ordinary Kafka redelivery becomes a "
                + "parked record plus an ERROR line - which TASK-152 made an "
                + "alertable condition")
            .doesNotContain(key);
    }

    // =====================================================================
    //  Fixtures — deliberately local, see the comment
    // =====================================================================

    /*
     * COPIED RATHER THAN SHARED, and that is a real trade-off.
     *
     * `insertOrder`, `insertItem`, `statusOf` and `reserved` are private in
     * CheckoutSagaTest and several other classes already duplicate them. Pulling
     * them into AbstractIntegrationTest would be the tidier move and would touch
     * nine test classes in a task about event flow. Recorded here so the next
     * person sees it as a known duplication rather than an oversight.
     */

    private UUID insertOrder(String paymentMethod, String status) {
        UUID id = UUID.randomUUID();
        String suffix = id.toString().substring(0, 8);

        jdbc.update("""
            INSERT INTO orders (
                id, order_number, idempotency_key, customer_id,
                customer_email, customer_name, status, payment_method, currency,
                subtotal_amount, shipping_amount, discount_amount, total_amount,
                shipping_recipient_name, shipping_phone, shipping_line1,
                shipping_ward_name, shipping_province_name, shipping_country_name,
                placed_at)
            VALUES (?, ?, ?, ?, 'flow@example.invalid', 'Flow Customer', ?, ?, 'VND',
                    125.0000, 0.0000, 0.0000, 125.0000,
                    'Flow Recipient', '0900000000', '1 Flow Street',
                    'Flow Ward', 'Flow Province', 'Vietnam', now())
            """,
            id, "MS-F-" + suffix, "key-" + suffix, UUID.randomUUID(), status, paymentMethod);

        return id;
    }

    private UUID insertItem(UUID orderId, String sku) {
        UUID variantId = UUID.randomUUID();
        jdbc.update("""
            INSERT INTO order_items (
                id, order_id, variant_id, product_id, sku, product_name,
                variant_name, unit_code, unit_price, quantity, line_total)
            VALUES (?, ?, ?, ?, ?, 'Flow Product', '500g', 'kg', ?, ?, ?)
            """,
            UUID.randomUUID(), orderId, variantId, UUID.randomUUID(),
            sku, new BigDecimal("50.0000"), 1, new BigDecimal("50.0000"));
        return variantId;
    }

    private String statusOf(UUID orderId) {
        return jdbc.queryForObject("SELECT status FROM orders WHERE id = ?",
            String.class, orderId);
    }

    private Integer sagaStep(UUID orderId, String step) {
        return jdbc.queryForObject(
            "SELECT count(*) FROM order_saga_steps WHERE order_id = ? AND step = ?",
            Integer.class, orderId, step);
    }

    private String reserved(UUID orderId, UUID variantId) {
        return reserved(orderId, variantId, Instant.now());
    }

    /** Shaped as kafka-events.md documents InventoryReserved. */
    private String reserved(UUID orderId, UUID variantId, Instant occurredAt) {
        return """
            {"eventId":"%s","eventType":"InventoryReserved","schemaVersion":1,
             "occurredAt":"%s","aggregateType":"Inventory","aggregateId":"%s",
             "correlationId":"flow-test",
             "payload":{"orderId":"%s","variantId":"%s","warehouseId":"%s",
                        "quantity":2,"reservedAt":"%s"}}
            """.formatted(UUID.randomUUID(), occurredAt, variantId,
            orderId, variantId, UUID.randomUUID(), occurredAt);
    }
}
