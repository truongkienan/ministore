package com.ministore.catalog.config;

import com.ministore.common.kafka.TopicRetention;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.config.TopicConfig;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * The broker runs with KAFKA_AUTO_CREATE_TOPICS_ENABLE=false, so product-events
 * must be declared. Declaring it here rather than by hand also pins the partition
 * count kafka-events.md specifies — a topic auto-created with one partition would
 * silently lose the per-product ordering the productId key is meant to give.
 *
 * Replication factor 1 because this is a single-broker development cluster.
 * Production needs at least 3; that belongs with Phase 17.
 *
 * @EnableScheduling is what makes the outbox relay run. Without it the relay bean
 * exists, the application starts cleanly, and nothing is ever published.
 */
@Configuration
@EnableScheduling
public class KafkaConfig {

    public static final String PRODUCT_EVENTS = "product-events";

    @Bean
    public NewTopic productEventsTopic() {
        return TopicBuilder.name(PRODUCT_EVENTS)
            .partitions(3)
            .replicas(1)
            .config(TopicConfig.RETENTION_MS_CONFIG, TopicRetention.forTopic(PRODUCT_EVENTS))
            .build();
    }
}
