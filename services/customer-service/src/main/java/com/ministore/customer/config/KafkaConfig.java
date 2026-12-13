package com.ministore.customer.config;

import com.ministore.common.kafka.TopicRetention;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.config.TopicConfig;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

import static com.ministore.common.kafka.KafkaErrorHandlingAutoConfiguration.DLT_SUFFIX;

/**
 * customer-service's Kafka topics — created by TASK-203.
 *
 * This service had no KafkaConfig at all until now, which was correct while it
 * only CONSUMED: customer-events belongs to customer-auth-service, which
 * declares it, and a consumer that creates its producer's topic can silently
 * fix the wrong partition count — the defect TASK-202 records.
 *
 * A dead-letter topic is different. It belongs to the consumer that failed, not
 * to the producer of the records in it, so customer-service owns
 * customer-events.dlt and nothing else would declare it. The broker runs with
 * KAFKA_AUTO_CREATE_TOPICS_ENABLE=false, so an undeclared destination means the
 * recoverer cannot publish and the record is lost for a second, more
 * embarrassing reason than the one that sent it there.
 *
 * No @EnableScheduling: this service has no outbox and publishes nothing.
 */
@Configuration
public class KafkaConfig {

    /** Consumed. Produced and declared by customer-auth-service. */
    public static final String CUSTOMER_EVENTS = "customer-events";

    /**
     * ONE PARTITION, against customer-events' 3.
     *
     * A dead-letter topic is read by a human during an investigation, not by a
     * consumer group needing throughput, so one partition gives a single
     * ordered log. It is also why common's recoverer resolves to partition -1
     * instead of keeping the source partition: a record from
     * customer-events partition 2 would have nowhere to go here.
     *
     * Unlike order-events.dlt, this one has a SINGLE consumer and therefore a
     * single owner — customer-service is the only service in this group — so
     * the shared-declaration problem that affects order-events.dlt does not
     * arise, and a replay from here reaches exactly the consumer that failed.
     */
    @Bean
    public NewTopic customerEventsDlt() {
        return TopicBuilder.name(CUSTOMER_EVENTS + DLT_SUFFIX).partitions(1).replicas(1).config(TopicConfig.RETENTION_MS_CONFIG, TopicRetention.forTopic(CUSTOMER_EVENTS + DLT_SUFFIX)).build();
    }
}
