package com.ministore.common.outbox;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Limit;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Polls unpublished rows through the partial index, publishes, stamps
 * published_at.
 *
 * ONE COPY, SHARED BY FOUR SERVICES — TASK-202. catalog, customer-auth and
 * inventory had relays that differed from each other by EXACTLY ONE LINE, the
 * topic constant. order-service had already generalised that line into a
 * routing method, which is why {@link #topicFor} is abstract here rather than
 * a constructor-injected topic name: the general case existed in the tree
 * before this extraction, and narrowing to a single topic per service would
 * have been a regression for order.
 *
 * AN ABSTRACT CLASS RATHER THAN AN AUTO-CONFIGURATION, deliberately. common is
 * not component-scanned by any service — their scans are rooted at
 * com.ministore.&lt;service&gt; — so a shared bean has to arrive either through
 * an @AutoConfiguration or through a subclass the service declares itself.
 * TASK-203 took the auto-configuration route for the Kafka error handler and
 * the lesson was that @ConditionalOnBean there sees only beans from
 * auto-configurations ordered earlier, which silently produced NO bean until
 * `afterName` was added. A subclass cannot fail that way: if the service does
 * not declare it, there is no relay and nothing pretends otherwise.
 *
 * The key is aggregateId, so every event for one aggregate lands on the same
 * partition and keeps its order. A different key, or none, would let a price
 * change overtake the creation that produced the variant it prices.
 *
 * THE KEY IS NECESSARY AND NOT SUFFICIENT, which is what TASK-216 is about.
 * Sharing a partition keeps events ordered only while a SINGLE writer appends
 * them, because partition order is the order of the send() calls. So the relay
 * claims whole AGGREGATES before publishing: a replica owns every unpublished
 * row of an aggregate for the duration of its transaction, and another replica
 * skips that aggregate entirely rather than taking the rows the first one has
 * not reached yet. See OutboxEventRepository#claimAggregates for why the unit
 * is the aggregate and not the row -- a row-level claim lets two replicas
 * publish one aggregate's consecutive events concurrently, which is the defect,
 * not the fix.
 *
 * Sends are synchronous. An async send would let the row be marked published
 * before the broker acknowledged it, which is the one failure the outbox exists
 * to make impossible.
 *
 * The batch stops at the first failure rather than skipping past it, so a broker
 * hiccup cannot reorder events for an aggregate. Everything after the failure is
 * simply retried on the next poll.
 *
 * Delivery is at-least-once by design: a crash after publishing but before the
 * commit re-sends the same rows, which is why every consumer in
 * kafka-events.md is made idempotent by a database constraint.
 *
 * SUBCLASSES CARRY THEIR OWN @Service AND @ConditionalOnProperty. This class
 * has neither, so it is never a bean on its own — a @Service here would be
 * invisible to every service's component scan anyway, and a
 * @ConditionalOnProperty would be read against a bean that does not exist.
 * Each service also needs @EnableScheduling, which all four already have on
 * their KafkaConfig; without it the relay bean exists and never runs.
 */
public abstract class AbstractOutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(AbstractOutboxRelay.class);
    private static final int BATCH = 50;

    /**
     * How many aggregates one poll claims.
     *
     * FIFTY, MATCHING BATCH -- AND AN EARLIER TEN WAS A REGRESSION I JUSTIFIED
     * WRONGLY. That justification said claiming fifty aggregates to publish
     * fifty rows "would mostly claim aggregates this poll never reaches", which
     * is true only when aggregates carry several events each. In the ordinary
     * case of ONE event per aggregate, fifty aggregates IS fifty rows -- so ten
     * would have published a fifth of what the pre-TASK-216 claim did per poll,
     * in the single-replica configuration that is actually running.
     *
     * Matching BATCH costs nothing. The claim locks at most one row per
     * aggregate, so fifty aggregates is the same fifty-row footprint the old
     * unlocked claim read anyway, and BATCH still bounds the transaction -- up
     * to fifty synchronous sends, each with a ten-second timeout, holding those
     * locks throughout. An over-claimed aggregate is released at commit and
     * taken by whichever replica polls next, in order, so over-claiming costs a
     * poll rather than correctness.
     *
     * The case where this matters is a BACKLOG -- a relay switched off, or a
     * broker outage -- which is both when draining speed counts and something
     * this project has actually had: TASK-152 found a consumer gated off for a
     * whole phase.
     *
     * REVERSAL TRIGGER: the claim query itself showing up as contention, at
     * which point this drops and the poll interval shortens instead.
     */
    private static final int AGGREGATES = 50;
    private static final long SEND_TIMEOUT_SECONDS = 10;

    private final OutboxEventRepository outbox;
    private final KafkaTemplate<String, String> kafka;
    private final ObjectMapper objectMapper;

    protected AbstractOutboxRelay(OutboxEventRepository outbox,
                                  KafkaTemplate<String, String> kafka,
                                  ObjectMapper objectMapper) {
        this.outbox = outbox;
        this.kafka = kafka;
        this.objectMapper = objectMapper;
    }

    /**
     * Which topic a row belongs on.
     *
     * Three of the four services return a constant. order-service routes on
     * aggregate_type, and THROWS on a value it does not recognise rather than
     * defaulting — that choice is worth preserving wherever this is
     * implemented. A default would send an audit record, or anything a future
     * task adds, to a topic where nobody is listening, and the row would be
     * marked published with the data silently gone. Throwing stops the relay
     * instead, which is loud and recoverable: the row stays unpublished and the
     * next poll retries it.
     *
     * That is the same trade the catch below makes for a failed send. A stuck
     * outbox is visible; a lost event is not.
     */
    protected abstract String topicFor(OutboxEvent event);

    /**
     * @Scheduled ON AN INHERITED METHOD IS DETECTED — Spring's
     * ScheduledAnnotationBeanPostProcessor walks the bean's whole class
     * hierarchy, so the annotation does not need repeating on each subclass.
     * That is not taken on faith: THREE of the four services — catalog,
     * inventory and order — have an OutboxRelayTest that inserts a row and
     * Awaitility-waits for the relay's own poll to publish it, so a relay that
     * exists but never fires fails them on a timeout rather than passing
     * quietly.
     *
     * Only customer-auth-service has no relay test, so for that one service
     * this path is proved by compilation and by the three suites above rather
     * than by its own.
     */
    @Scheduled(fixedDelayString = "${ministore.outbox.poll-interval-ms:1000}")
    @Transactional
    public void publishPending() {
        // Claim first, then read. Both statements run in this method's
        // transaction, so the claim's locks are still held when the rows are
        // fetched and published, and are released only at commit.
        List<UUID> claimed = outbox.claimAggregates(AGGREGATES);

        if (claimed.isEmpty()) {
            return;
        }

        List<OutboxEvent> pending =
            outbox.findByPublishedAtIsNullAndAggregateIdInOrderByCreatedAtAscIdAsc(
                claimed, Limit.of(BATCH));

        if (pending.isEmpty()) {
            return;
        }

        for (OutboxEvent event : pending) {
            try {
                kafka.send(topicFor(event),
                        event.getAggregateId().toString(),
                        objectMapper.writeValueAsString(EventEnvelope.of(event)))
                    .get(SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS);

                // The entity is managed, so this UPDATE flushes at commit.
                event.markPublished();

            } catch (Exception ex) {
                log.warn("Outbox relay stopped at {} ({}): {}",
                    event.getId(), event.getEventType(), ex.getMessage());
                return;
            }
        }

        log.info("Published {} outbox event(s)", pending.size());
    }
}
