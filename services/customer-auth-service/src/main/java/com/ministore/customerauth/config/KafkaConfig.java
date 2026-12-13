package com.ministore.customerauth.config;

import com.ministore.common.kafka.TopicRetention;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.config.TopicConfig;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * The broker runs with auto-create disabled, so customer-events is declared
 * here by its owner. 3 partitions and the customerId key come straight from
 * kafka-events.md; an auto-created topic would have had one partition and
 * silently lost the per-customer ordering the key exists to provide.
 *
 * @EnableScheduling is what makes the relay run. Without it the bean exists,
 * the application starts cleanly, and nothing is ever published — which is
 * indistinguishable from this service's state for the last three weeks.
 */
@Configuration
@EnableScheduling
public class KafkaConfig {

    public static final String CUSTOMER_EVENTS = "customer-events";

    @Bean
    public NewTopic customerEventsTopic() {
        return TopicBuilder.name(CUSTOMER_EVENTS).partitions(3).replicas(1).config(TopicConfig.RETENTION_MS_CONFIG, TopicRetention.forTopic(CUSTOMER_EVENTS)).build();
    }
}
