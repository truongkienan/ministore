package com.ministore.cart.config;

import com.ministore.common.kafka.TopicRetention;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.config.TopicConfig;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

import static com.ministore.common.kafka.KafkaErrorHandlingAutoConfiguration.DLT_SUFFIX;

/**
 * The topic cart-service listens to, and the dead-letter topic it parks into.
 *
 * THIS CLASS USED TO HAVE NO @Bean AT ALL, and its own comment said so.
 * TASK-203 changed that: a dead-letter topic belongs to the CONSUMER that
 * failed, so cart-service has to declare its own, and the broker runs with
 * auto-creation disabled so nothing else will.
 *
 * Still NO NewTopic for order-events itself. That belongs to order-service,
 * which declares it at the 6 partitions kafka-events.md specifies. A consumer
 * that creates its producer's topic can silently create it with the wrong
 * partition count and break the ordering that keying depends on — the defect
 * TASK-202 records.
 *
 * Still no @EnableScheduling either, unlike every other service's KafkaConfig.
 * cart-service has no outbox and no relay to schedule, because it publishes
 * nothing.
 */
@Configuration
public class KafkaConfig {

    public static final String ORDER_EVENTS = "order-events";

    /**
     * ALSO DECLARED BY inventory-service, which consumes the same topic.
     *
     * `{topic}.dlt` cannot say which consumer failed, so both services name the
     * same dead-letter topic — the two-services-one-topic pattern TASK-202
     * flags. It is safe here and nowhere else in this project because the two
     * declarations are IDENTICAL: one partition, one replica. TASK-202's defect
     * was order-events declared at 3 by one service and 6 by another, where
     * whichever started first won silently. Two identical declarations cannot
     * disagree.
     *
     * The consequence is real and recorded rather than discovered: a replay
     * from order-events.dlt redelivers to cart-service AND inventory-service,
     * and the consumer-group header is the only thing identifying which one
     * originally failed. Naming each DLT after its consumer group would have
     * avoided it; kafka-events.md names dead-letter topics after their sources,
     * and that contract won.
     */
    @Bean
    public NewTopic orderEventsDlt() {
        return TopicBuilder.name(ORDER_EVENTS + DLT_SUFFIX).partitions(1).replicas(1).config(TopicConfig.RETENTION_MS_CONFIG, TopicRetention.forTopic(ORDER_EVENTS + DLT_SUFFIX)).build();
    }
}
