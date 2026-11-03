package com.ministore.order.config;

import com.ministore.order.domain.OutboxAggregate;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.util.Map;

/**
 * The topics order-service publishes to.
 *
 * @EnableScheduling is what makes the outbox relay run. Without it the bean
 * exists, the rows accumulate, and nothing is ever published — a failure that
 * looks like Kafka being broken rather than a missing annotation.
 */
@Configuration
@EnableScheduling
public class KafkaConfig {

    /**
     * SIX partitions, as kafka-events.md's topics table specifies — not a number
     * chosen here. That document explains why: Kafka can increase a count later
     * but never decrease it, and increasing changes the key-to-partition
     * mapping, silently breaking ordering for keys already in flight.
     *
     * inventory-service declares this same topic, also at 6. Whichever service
     * starts first creates it and the other's NewTopic is a no-op, so the two
     * agreeing is what keeps that harmless.
     */
    public static final String ORDER_EVENTS = "order-events";

    /**
     * Audit records, added by TASK-096 Stage B.
     *
     * A SEPARATE topic rather than riding on order-events, for two reasons.
     * internal-identity would otherwise have to consume every order event and
     * discard most of them, mixing an audit concern into a business stream. And
     * retention differs: order-events keeps 30 days, while an audit trail exists
     * to be read long after the fact — the point of auditing is the question
     * nobody thought to ask at the time.
     *
     * Three partitions, not six. Audit volume is one record per administrative
     * action, which is orders of magnitude below order traffic, and a count can
     * be raised later but never lowered.
     */
    public static final String AUDIT_EVENTS = "audit-events";

    /**
     * CONSUMED, not produced — TASK-097's saga reads it.
     *
     * Deliberately has NO NewTopic bean, unlike the two above. inventory-service
     * produces this topic and declares it at 3 partitions; a consumer that also
     * declares its producer's topic can win the race and create it with the
     * wrong count, and a partition count can be raised but never lowered. That
     * is precisely the defect TASK-202 records for order-events, where two
     * services both declare it.
     *
     * The consequence of not declaring it is that order-service starting first
     * against an empty broker finds no topic. With auto-creation that yields a
     * default-partitioned topic; without it the listener logs UNKNOWN_TOPIC and
     * retries until inventory-service creates it. Both are better than silently
     * fixing the partition count wrong.
     */
    public static final String INVENTORY_EVENTS = "inventory-events";

    /**
     * CONSUMED, and by a listener that is OFF until Phase 10 — TASK-099.
     *
     * No NewTopic bean here either: payment-service produces this topic and
     * declares it at the 6 partitions kafka-events.md specifies. order-service
     * declaring it would be the two-services-one-topic race TASK-202 records.
     *
     * payment-service does not exist yet, so nothing creates this topic and
     * PaymentEventListener is gated on ministore.payment-events.enabled,
     * defaulting to false. The broker's KAFKA_AUTO_CREATE_TOPICS_ENABLE=false is
     * what makes that a tidiness decision rather than a correctness one — with
     * auto-creation on, a consumer starting first would create the topic at the
     * broker default partition count, which can be raised but never lowered.
     */
    public static final String PAYMENT_EVENTS = "payment-events";

    /**
     * Which topic an outbox row belongs on, keyed by its aggregate_type.
     *
     * The relay used to hardcode ORDER_EVENTS for every row, which was fine
     * while order-service published one kind of event. Routing by
     * aggregate_type rather than adding a `topic` column to outbox_events keeps
     * the decision in code where it can be read next to the topic constants —
     * a column would put it in data, one row at a time, with nothing to check
     * it against.
     */
    public static final Map<OutboxAggregate, String> TOPIC_BY_AGGREGATE = Map.of(
        OutboxAggregate.ORDER, ORDER_EVENTS,
        OutboxAggregate.AUDIT, AUDIT_EVENTS);

    @Bean
    public NewTopic orderEventsTopic() {
        return TopicBuilder.name(ORDER_EVENTS)
            .partitions(6)
            .replicas(1)
            .build();
    }

    /**
     * Declared here because order-service PRODUCES it. internal-identity
     * consumes it and must not declare it — a consumer that creates its
     * producer's topic can silently create it with the wrong partition count,
     * which is the defect TASK-202 records for order-events.
     */
    @Bean
    public NewTopic auditEventsTopic() {
        return TopicBuilder.name(AUDIT_EVENTS)
            .partitions(3)
            .replicas(1)
            .build();
    }
}
