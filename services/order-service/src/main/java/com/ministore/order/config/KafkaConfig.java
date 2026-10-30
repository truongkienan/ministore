package com.ministore.order.config;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * order-events, the topic order-service owns.
 *
 * @EnableScheduling is what makes the outbox relay run. Without it the bean
 * exists, the rows accumulate, and nothing is ever published — a failure that
 * looks like Kafka being broken rather than a missing annotation.
 *
 * Three partitions, keyed by order id at the send site. kafka-events.md
 * guarantees ordering per key, which is what makes
 * OrderCreated → OrderConfirmed → OrderShipped arrive in order for one order
 * while different orders proceed in parallel.
 */
@Configuration
@EnableScheduling
public class KafkaConfig {

    public static final String ORDER_EVENTS = "order-events";

    @Bean
    public NewTopic orderEventsTopic() {
        return TopicBuilder.name(ORDER_EVENTS)
            .partitions(6)
            .replicas(1)
            .build();
    }
}
