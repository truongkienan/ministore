package com.ministore.order;

import com.ministore.common.outbox.OutboxEventRepository;
import com.ministore.order.service.OutboxRelay;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.kafka.test.utils.KafkaTestUtils;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * TWO RELAYS, ONE OUTBOX TABLE — TASK-216.
 *
 * Every other relay test in this project drives ONE relay, which is why a
 * row-level claim would have passed all five of them. The defect this class
 * exists for appears only with two, so this is the one test that can tell the
 * aggregate-scoped claim from the row-scoped one that TASK-216 originally
 * proposed. Change Log v14.19 records that reasoning; this class is what makes
 * it tested rather than merely argued.
 *
 * WHAT MAKES TWO REPLICAS IS TWO TRANSACTIONS, NOT TWO OBJECTS. A relay holds
 * no per-instance state, so a second pod and a second thread in its own
 * transaction are the same thing as far as the claim is concerned — the lock is
 * held by the transaction. Two instances are built anyway, because the thing
 * being modelled is two pods and the test should look like it.
 *
 * THE SCHEDULED RELAY IS SWITCHED OFF HERE and both instances are constructed
 * by hand. With the bean enabled a third actor would be polling on its own
 * timer, so a failure could not be attributed and a pass would not mean much.
 * That is also why OutboxRelay carries @ConditionalOnProperty at all.
 */
@EmbeddedKafka(partitions = 6, topics = "order-events")
@TestPropertySource(properties = {
    "ministore.outbox.relay.enabled=false",
    "spring.kafka.bootstrap-servers=${spring.embedded.kafka.brokers}",
    "spring.kafka.admin.auto-create=true"
})
class OutboxConcurrentRelayTest extends AbstractIntegrationTest {

    /**
     * SIXTY, which is deliberately more than AbstractOutboxRelay's
     * AGGREGATES = 50. With no more aggregates than the claim limit, the first
     * replica takes every one of them and the second finds nothing -- so the
     * two never overlap and this proves only that a single relay still works,
     * which five other tests already prove. Sixty guarantees the second replica
     * has real work while the first is mid-transaction.
     *
     * THIS NUMBER TRACKS AGGREGATES AND MUST STAY ABOVE IT. It was sixteen
     * against a limit of ten, until that limit was corrected upward for being a
     * throughput regression.
     */
    private static final int AGGREGATE_COUNT = 60;
    private static final int EVENTS_PER_AGGREGATE = 3;
    private static final int TOTAL = AGGREGATE_COUNT * EVENTS_PER_AGGREGATE;

    @Autowired private OutboxEventRepository outbox;
    @Autowired private KafkaTemplate<String, String> kafka;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private PlatformTransactionManager txManager;
    @Autowired private EmbeddedKafkaBroker broker;

    @BeforeEach
    void emptyTheOutbox() {
        jdbc.update("DELETE FROM outbox_events");
    }

    /**
     * The property the whole task turns on, asserted deterministically.
     *
     * Replica A claims inside a transaction and is held there by a latch;
     * replica B then claims in its own transaction while A's locks are still
     * held. B must get a DISJOINT set — and, because the claim returns one row
     * per aggregate and A holds the only candidate row for each of its own, B
     * must not see A's aggregates at all.
     *
     * No Awaitility and no sleep: the latch makes the overlap certain rather
     * than likely, so this cannot pass by the two transactions missing each
     * other.
     */
    @Test
    void twoReplicasNeverClaimTheSameAggregate() throws Exception {
        insertFourAggregatesOfTwoEvents();

        CountDownLatch aHasClaimed = new CountDownLatch(1);
        CountDownLatch releaseA = new CountDownLatch(1);
        List<UUID> claimedByA = Collections.synchronizedList(new ArrayList<>());

        Thread replicaA = new Thread(() -> new TransactionTemplate(txManager).execute(status -> {
            claimedByA.addAll(outbox.claimAggregates(1));
            aHasClaimed.countDown();
            try {
                releaseA.await(20, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            return null;
        }), "replica-A");

        replicaA.start();
        assertThat(aHasClaimed.await(20, TimeUnit.SECONDS))
            .as("replica A should have claimed before the assertions run")
            .isTrue();

        List<UUID> claimedByB =
            new TransactionTemplate(txManager).execute(status -> outbox.claimAggregates(10));

        releaseA.countDown();
        replicaA.join(20_000);

        // ONE aggregate for A, deliberately. Claiming two lets a broken row-level
        // claim return a single aggregate TWICE -- which still satisfies a size
        // assertion and leaves B's set genuinely disjoint, so the disjointness
        // assertion below would never fire and the probe would be caught by an
        // incidental check instead of by the property under test. Measured: with
        // claimAggregates(2) the row-level break failed only on the size.
        assertThat(claimedByA).hasSize(1);
        assertThat(claimedByB)
            .as("B must not be handed an aggregate A is holding")
            .doesNotContainAnyElementsOf(claimedByA);
        assertThat(claimedByB)
            .as("B should still get the three aggregates A did not take")
            .hasSize(3);
    }

    /**
     * THE TIE CASE, which the other tests cannot reach.
     *
     * They space created_at a second apart, so the claim's row-value
     * comparison never has to break a tie and a created_at-only comparison
     * would pass all of them. Two events of one aggregate are written in ONE
     * transaction by Instant.now(), which is not guaranteed to advance between
     * them, so the tie is ordinary rather than exotic.
     *
     * ASSERTS DISTINCTNESS, which is the property that actually matters. Under
     * a created_at-only comparison BOTH tied rows qualify as "the oldest", so
     * the claim returns the aggregate twice -- and under concurrency
     * SKIP LOCKED then hands one of those rows to each of two replicas, which
     * is precisely the defect the aggregate claim exists to remove. One
     * transaction cannot show the split; it can show the duplicate that causes
     * it, deterministically and with no second thread.
     */
    @Test
    void aTieOnCreatedAtStillYieldsOneClaimPerAggregate() {
        UUID aggregateId = UUID.randomUUID();
        insertRow(aggregateId, 0, 0);
        insertRow(aggregateId, 1, 0);

        assertThat(jdbc.queryForObject(
            "SELECT count(DISTINCT created_at) FROM outbox_events", Integer.class))
            .as("the two rows must really share a timestamp, or this test proves nothing")
            .isEqualTo(1);

        List<UUID> claimed =
            new TransactionTemplate(txManager).execute(status -> outbox.claimAggregates(10));

        assertThat(claimed)
            .as("one claim per aggregate, even when its oldest row is tied")
            .containsExactly(aggregateId);
    }

    /**
     * THE NEGATIVE CONTROL: the claim TASK-216 originally proposed, run the
     * same way, hands one aggregate to both replicas.
     *
     * This asserts a fact about PostgreSQL rather than about our code, and it
     * earns its place for that reason — it is the measurement behind v14.19.
     * Without it, "a row-level claim would not have been enough" is an argument
     * in a changelog that the next person is free to disbelieve while
     * simplifying the claim back to a derived method.
     *
     * A holds the oldest row; B's row-level claim returns the SAME aggregate's
     * next row, because SKIP LOCKED skips the locked row and nothing stops it
     * taking the one behind it.
     */
    @Test
    void aRowLevelClaimWouldHaveHandedOneAggregateToBothReplicas() throws Exception {
        insertFourAggregatesOfTwoEvents();

        String rowLevelClaim = """
            SELECT aggregate_id FROM outbox_events
             WHERE published_at IS NULL
             ORDER BY created_at
             LIMIT ? FOR UPDATE SKIP LOCKED
            """;

        CountDownLatch aHasClaimed = new CountDownLatch(1);
        CountDownLatch releaseA = new CountDownLatch(1);
        List<UUID> claimedByA = Collections.synchronizedList(new ArrayList<>());

        Thread replicaA = new Thread(() -> new TransactionTemplate(txManager).execute(status -> {
            claimedByA.addAll(jdbc.queryForList(rowLevelClaim, UUID.class, 1));
            aHasClaimed.countDown();
            try {
                releaseA.await(20, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            return null;
        }), "replica-A-row-level");

        replicaA.start();
        assertThat(aHasClaimed.await(20, TimeUnit.SECONDS)).isTrue();

        List<UUID> claimedByB = new TransactionTemplate(txManager)
            .execute(status -> jdbc.queryForList(rowLevelClaim, UUID.class, 10));

        releaseA.countDown();
        replicaA.join(20_000);

        assertThat(claimedByA).hasSize(1);
        assertThat(claimedByB)
            .as("the row-level claim gives B the very aggregate A is publishing — "
                + "this is the defect the aggregate-scoped claim removes")
            .containsAnyElementsOf(claimedByA);
    }

    /**
     * TASK-216's own expected result: two relays, one table, every row published
     * exactly once and every aggregate still in order on the topic.
     *
     * Exactly once is assertable here because nothing crashes. The relay is
     * at-least-once by design — a crash between the send and the commit
     * re-sends — so this asserts the no-failure case, which is the one a
     * duplicate would mean a claim defect rather than a recovery.
     *
     * The ordering assertion is the one that matters, and it is per KEY rather
     * than global: Kafka orders a partition, every event of one aggregate
     * shares a partition through the key, and two aggregates interleaving in
     * one partition is not a violation for either of them.
     */
    @Test
    void twoRelaysPublishEveryRowExactlyOnceAndKeepEachAggregateInOrder() throws Exception {
        List<UUID> aggregateIds = insertManyAggregates();

        OutboxRelay replicaA = new OutboxRelay(outbox, kafka, objectMapper);
        OutboxRelay replicaB = new OutboxRelay(outbox, kafka, objectMapper);

        Thread threadA = relayThread(replicaA, "replica-A");
        Thread threadB = relayThread(replicaB, "replica-B");
        threadA.start();
        threadB.start();
        threadA.join(120_000);
        threadB.join(120_000);

        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM outbox_events WHERE published_at IS NULL", Integer.class))
            .as("both replicas together should have drained the outbox")
            .isZero();

        List<ConsumerRecord<String, String>> delivered = drainTopic();

        assertThat(delivered)
            .as("every row published exactly once — no replica re-sent another's work")
            .hasSize(TOTAL);

        Map<String, List<Integer>> stepsByAggregate = new LinkedHashMap<>();
        for (ConsumerRecord<String, String> record : delivered) {
            String eventType = objectMapper.readTree(record.value()).get("eventType").asString();
            stepsByAggregate
                .computeIfAbsent(record.key(), key -> new ArrayList<>())
                .add(Integer.parseInt(eventType.substring("Step-".length())));
        }

        assertThat(stepsByAggregate).hasSize(AGGREGATE_COUNT);
        List<Integer> inOrder = new ArrayList<>();
        for (int step = 0; step < EVENTS_PER_AGGREGATE; step++) {
            inOrder.add(step);
        }
        for (UUID aggregateId : aggregateIds) {
            assertThat(stepsByAggregate.get(aggregateId.toString()))
                .as("aggregate %s must arrive in the order it was written", aggregateId)
                .containsExactlyElementsOf(inOrder);
        }
    }

    /**
     * Each replica polls in its OWN transaction, which is what makes it a
     * replica. A hand-built relay has no proxy, so @Transactional on
     * publishPending is inert and this template is the only transaction there
     * is — without it each statement would commit on its own and the claim's
     * locks would be released before the first send.
     */
    private Thread relayThread(OutboxRelay relay, String name) {
        return new Thread(() -> {
            TransactionTemplate tx = new TransactionTemplate(txManager);
            for (int poll = 0; poll < 200; poll++) {
                Integer remaining = jdbc.queryForObject(
                    "SELECT count(*) FROM outbox_events WHERE published_at IS NULL",
                    Integer.class);
                if (remaining != null && remaining == 0) {
                    return;
                }
                tx.execute(status -> {
                    relay.publishPending();
                    return null;
                });
            }
        }, name);
    }

    private List<ConsumerRecord<String, String>> drainTopic() {
        Map<String, Object> props =
            KafkaTestUtils.consumerProps(broker.getBrokersAsString(), "task-216-drain", "true");
        // Set explicitly: this consumer subscribes AFTER both relays have
        // published, so a "latest" reset would read an empty topic and the
        // exactly-once assertion would fail for a reason that has nothing to do
        // with the claim.
        props.put("auto.offset.reset", "earliest");
        List<ConsumerRecord<String, String>> all = new ArrayList<>();
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(
            props, new org.apache.kafka.common.serialization.StringDeserializer(),
            new org.apache.kafka.common.serialization.StringDeserializer())) {
            consumer.subscribe(List.of("order-events"));
            long deadline = System.currentTimeMillis() + 60_000;
            while (all.size() < TOTAL && System.currentTimeMillis() < deadline) {
                ConsumerRecords<String, String> batch = consumer.poll(Duration.ofMillis(500));
                batch.forEach(all::add);
            }
        }
        return all;
    }

    private void insertFourAggregatesOfTwoEvents() {
        for (int aggregate = 0; aggregate < 4; aggregate++) {
            UUID aggregateId = UUID.randomUUID();
            for (int step = 0; step < 2; step++) {
                insertRow(aggregateId, step, aggregate * 2 + step);
            }
        }
    }

    private List<UUID> insertManyAggregates() {
        List<UUID> ids = new ArrayList<>();
        int tick = 0;
        for (int aggregate = 0; aggregate < AGGREGATE_COUNT; aggregate++) {
            UUID aggregateId = UUID.randomUUID();
            ids.add(aggregateId);
            for (int step = 0; step < EVENTS_PER_AGGREGATE; step++) {
                insertRow(aggregateId, step, tick++);
            }
        }
        return ids;
    }

    /**
     * created_at is set EXPLICITLY rather than defaulted to now().
     *
     * The claim and the publish both order by (created_at, id), so a test that
     * let the default fill it in would be asserting an order it had not
     * actually specified — and on a fast insert loop several rows can share a
     * microsecond, which is the tie case the row value exists to settle.
     * Spacing the ticks a second apart makes the intended order unambiguous.
     */
    private void insertRow(UUID aggregateId, int step, int tick) {
        jdbc.update("""
            INSERT INTO outbox_events
                (id, aggregate_type, aggregate_id, event_type, payload, created_at)
            VALUES (?, 'ORDER', ?, ?, ?::jsonb, TIMESTAMPTZ '2026-01-01 00:00:00+00' + (? * INTERVAL '1 second'))
            """,
            UUID.randomUUID(), aggregateId, "Step-" + step,
            "{\"step\":" + step + "}", tick);
    }
}
