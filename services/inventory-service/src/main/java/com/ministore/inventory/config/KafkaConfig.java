package com.ministore.inventory.config;

import org.apache.kafka.clients.admin.NewTopic;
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

    @Bean
    public NewTopic inventoryEventsTopic() {
        return TopicBuilder.name(INVENTORY_EVENTS).partitions(3).replicas(1).build();
    }

    @Bean
    public NewTopic orderEventsTopic() {
        return TopicBuilder.name(ORDER_EVENTS).partitions(6).replicas(1).build();
    }
}
