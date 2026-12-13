package com.ministore.notification.config;

import com.ministore.common.kafka.KafkaErrorHandlingAutoConfiguration;
import com.ministore.common.kafka.TopicRetention;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.config.TopicConfig;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

/**
 * The topics notification-service consumes — TASK-113, and the two it parks
 * failures into — TASK-151.
 *
 * ---------------------------------------------------------------------------
 * IT DECLARES NO NewTopic FOR A TOPIC IT CONSUMES, AND THAT IS THE RULE.
 * ---------------------------------------------------------------------------
 * A topic is declared by the service that OWNS it: order-service declares
 * `order-events`, payment-service declares `payment-events`. This service only
 * reads them. Declaring a `NewTopic` here would let notification-service
 * create a topic that nobody publishes to if a name were ever misspelled, and
 * the misspelling would look healthy.
 *
 * v11.6 records the other half of that reasoning: `auto.create.topics.enable`
 * is false on this broker, so an unknown topic is a loud failure rather than a
 * silent empty stream.
 *
 * ---------------------------------------------------------------------------
 * A DEAD-LETTER TOPIC IS THE OPPOSITE CASE: THE CONSUMER DECLARES IT.
 * ---------------------------------------------------------------------------
 * `{topic}.dlt` cannot say which consumer failed, so it belongs to whoever
 * failed rather than to whoever produced. Every other consumer in this project
 * follows that rule — `audit-events.dlt` by internal-identity,
 * `product-events.dlt` by inventory, `inventory-events.dlt` by order,
 * `order-events.dlt` by cart, inventory AND payment.
 *
 * THIS SERVICE DECLARED NEITHER UNTIL TASK-151, because it is the ELEVENTH
 * service and TASK-203 built the error handler when there were ten. Its
 * parking worked anyway — `order-events.dlt` exists because three other
 * consumers declare it and `payment-events.dlt` because order-service does —
 * which is precisely why nothing noticed. The rule was being satisfied by
 * coincidence, and the coincidence would have ended the moment this service
 * subscribed to a topic it was the only consumer of.
 *
 * ---------------------------------------------------------------------------
 * ONE CONSUMER GROUP PER TOPIC, NAMED FOR THIS SERVICE.
 * ---------------------------------------------------------------------------
 * `kafka-events.md` fixes the convention as `<service>.<topic>`, and the
 * groups it lists for this service are exactly these two. Sharing one group
 * across both topics would work and would make the offsets harder to reason
 * about: a reset of one would move the other.
 */
@Configuration
public class KafkaConfig {

    /** Owned and declared by order-service. */
    public static final String ORDER_EVENTS = "order-events";

    /** Owned and declared by payment-service. */
    public static final String PAYMENT_EVENTS = "payment-events";

    public static final String ORDER_EVENTS_GROUP = "notification-service.order-events";
    public static final String PAYMENT_EVENTS_GROUP = "notification-service.payment-events";

    /**
     * A FOURTH declarer of `order-events.dlt`, and identical to the other
     * three at one partition.
     *
     * `TopicDeclarationTest` asserts that agreement, which is the thing that
     * actually matters when several services declare one topic: Kafka never
     * shrinks a topic, so whichever service wins the startup race wins
     * permanently and every other declaration becomes a silent no-op.
     *
     * One partition deliberately — a dead-letter topic is sized for human
     * inspection, not throughput, and the recoverer resolves to partition -1
     * so the producer picks regardless.
     */
    @Bean
    public NewTopic orderEventsDlt() {
        return TopicBuilder.name(ORDER_EVENTS + KafkaErrorHandlingAutoConfiguration.DLT_SUFFIX)
            .partitions(1)
            .replicas(1)
            .config(TopicConfig.RETENTION_MS_CONFIG, TopicRetention.forTopic(ORDER_EVENTS + KafkaErrorHandlingAutoConfiguration.DLT_SUFFIX))
            .build();
    }

    /**
     * And a second declarer of `payment-events.dlt`, after order-service.
     *
     * This one is the sharper half of TASK-151's finding. order-service starts
     * NINTH in `start-all.sh` and this service ELEVENTH, so the ordering
     * happens to be safe today — but `start-all.sh` is one file's array, not a
     * guarantee, and under Kubernetes (Phase 17) there is no ordering at all.
     * A consumer that fails before its parking space exists has the record
     * dropped by the recoverer's own publish failing, which turns the one
     * mechanism against silent loss into another source of it.
     */
    @Bean
    public NewTopic paymentEventsDlt() {
        return TopicBuilder.name(PAYMENT_EVENTS + KafkaErrorHandlingAutoConfiguration.DLT_SUFFIX)
            .partitions(1)
            .replicas(1)
            .config(TopicConfig.RETENTION_MS_CONFIG, TopicRetention.forTopic(PAYMENT_EVENTS + KafkaErrorHandlingAutoConfiguration.DLT_SUFFIX))
            .build();
    }
}
