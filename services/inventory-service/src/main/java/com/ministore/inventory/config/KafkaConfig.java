package com.ministore.inventory.config;

import com.ministore.common.kafka.TopicRetention;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.config.TopicConfig;
import static com.ministore.common.kafka.KafkaErrorHandlingAutoConfiguration.DLT_SUFFIX;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * The broker runs with auto-create disabled, so both topics are declared here.
 *
 * order-events is declared by a CONSUMER, which is unusual: order-service owns
 * it and arrives in Phase 9. Until then nothing would create it, and a consumer
 * subscribing to a missing topic simply waits. Declaring it also pins the 6
 * partitions and the orderId key that kafka-events.md specifies, so Phase 9
 * inherits the right shape rather than whatever auto-create would have produced.
 *
 * @EnableScheduling is what makes the outbox relay run. Without it the bean
 * exists, the application starts cleanly, and nothing is ever published.
 */
@Configuration
@EnableScheduling
public class KafkaConfig {

    public static final String INVENTORY_EVENTS = "inventory-events";
    public static final String ORDER_EVENTS = "order-events";

    /**
     * Consumed, produced by catalog-service, which declares it. Named here only
     * so its dead-letter topic can be derived from one constant rather than a
     * literal repeated in two places.
     */
    public static final String PRODUCT_EVENTS = "product-events";

    @Bean
    public NewTopic inventoryEventsTopic() {
        return TopicBuilder.name(INVENTORY_EVENTS).partitions(3).replicas(1).config(TopicConfig.RETENTION_MS_CONFIG, TopicRetention.forTopic(INVENTORY_EVENTS)).build();
    }

    @Bean
    public NewTopic orderEventsTopic() {
        return TopicBuilder.name(ORDER_EVENTS).partitions(6).replicas(1).config(TopicConfig.RETENTION_MS_CONFIG, TopicRetention.forTopic(ORDER_EVENTS)).build();
    }

    // ------------------------------------------- TASK-203, dead-letter topics

    /**
     * The dead-letter topics for the two topics this service CONSUMES.
     *
     * ONE PARTITION each, against their sources' 6 and 3. A dead-letter topic
     * is read by a human during an investigation, not by a consumer group
     * needing throughput, and one partition means a single ordered log. It is
     * also why common's recoverer resolves to partition -1 rather than keeping
     * the source partition: a record from order-events partition 4 has nowhere
     * to go here.
     *
     * ORDER-EVENTS.DLT IS DECLARED BY TWO SERVICES, here and in cart-service,
     * because both consume order-events and `{topic}.dlt` cannot distinguish
     * which consumer failed. That is the pattern TASK-202 records as a defect —
     * and it is survivable only because these two declarations are IDENTICAL.
     * TASK-202's case was order-events declared at 3 partitions by one service
     * and 6 by another, where whichever started first silently won. Here both
     * say one partition, so they cannot disagree.
     *
     * The alternative was naming each after its consumer group —
     * inventory-service.order-events.dlt — which gives every DLT a single owner
     * and makes a replay target exactly the consumer that failed. It was not
     * taken because kafka-events.md names five dead-letter topics after their
     * sources, and departing from a written contract needs a stronger reason
     * than tidiness. The consequence, recorded rather than discovered: a replay
     * from order-events.dlt redelivers to inventory AND cart, and the
     * consumer-group header is the only thing that says which one originally
     * failed.
     */
    @Bean
    public NewTopic orderEventsDlt() {
        return TopicBuilder.name(ORDER_EVENTS + DLT_SUFFIX).partitions(1).replicas(1).config(TopicConfig.RETENTION_MS_CONFIG, TopicRetention.forTopic(ORDER_EVENTS + DLT_SUFFIX)).build();
    }

    @Bean
    public NewTopic productEventsDlt() {
        return TopicBuilder.name(PRODUCT_EVENTS + DLT_SUFFIX).partitions(1).replicas(1).config(TopicConfig.RETENTION_MS_CONFIG, TopicRetention.forTopic(PRODUCT_EVENTS + DLT_SUFFIX)).build();
    }
}
