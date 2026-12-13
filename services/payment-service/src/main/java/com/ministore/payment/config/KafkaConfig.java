package com.ministore.payment.config;

import com.ministore.common.kafka.KafkaErrorHandlingAutoConfiguration;
import com.ministore.common.kafka.TopicRetention;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.config.TopicConfig;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * payment-service's Kafka wiring — TASK-103, and this service's first.
 *
 * @EnableScheduling is what makes the outbox relay run. Without it the relay
 * bean exists, is injected, and never fires — the whole mechanism silently
 * inert, which is the failure mode this project has now hit in four different
 * disguises. Every other service with an outbox carries this annotation on its
 * own KafkaConfig for the same reason.
 */
@Configuration
@EnableScheduling
public class KafkaConfig {

    /** Consumed. Produced and declared by order-service at 6 partitions. */
    public static final String ORDER_EVENTS = "order-events";

    /** Produced by this service. */
    public static final String PAYMENT_EVENTS = "payment-events";

    /** One consumer group per service per topic, per kafka-events.md. */
    public static final String ORDER_EVENTS_GROUP = "payment-service.order-events";

    /**
     * SIX partitions, as kafka-events.md's topics table specifies, and
     * order-service's own KafkaConfig already says to expect it: "payment-service
     * produces this topic and declares it at the 6 partitions kafka-events.md
     * specifies." TopicDeclarationTest in common now asserts that this number
     * matches the document, so a typo fails the build rather than producing a
     * topic the spec disagrees with.
     *
     * Keyed by orderId, which is why six: every payment attempt for one order
     * lands in one partition, so a retry after a failure is processed after the
     * failure it retries.
     */
    @Bean
    public NewTopic paymentEventsTopic() {
        return TopicBuilder.name(PAYMENT_EVENTS)
            .partitions(6)
            .replicas(1)
            .config(TopicConfig.RETENTION_MS_CONFIG, TopicRetention.forTopic(PAYMENT_EVENTS))
            .build();
    }

    /**
     * NO NewTopic for order-events. order-service owns and declares it;
     * inventory-service declares it too, which Change Log v11.6 establishes is
     * correct rather than duplication — the broker has
     * auto.create.topics.enable=false and order-service starts ninth, so a
     * consumer starting earlier needs the topic to already exist.
     *
     * THE DLT IS DECLARED HERE, THOUGH, by the rule v11.6 recorded: the consumer
     * declares its own parking space. Every dead-letter topic in this project
     * follows it — audit-events.dlt by internal-identity, product-events.dlt by
     * inventory, inventory-events.dlt by order. This service consumes
     * order-events, so if its listener fails it needs somewhere to park, and a
     * DLT that does not exist when the recoverer reaches for it turns a parked
     * record back into a lost one.
     *
     * A THIRD declarer of order-events.dlt, after inventory and cart, and
     * identical to both at 1 partition — TopicDeclarationTest asserts that
     * agreement, which is the thing that actually matters when several services
     * declare one topic.
     *
     * One partition deliberately: a dead-letter topic is sized for human
     * inspection, not throughput.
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
     * NO NewTopic for payment-events.dlt either. order-service consumes
     * payment-events and declares that DLT — the same rule, applied from the
     * other side.
     */
}
