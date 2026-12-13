package com.ministore.internalidentity.config;

import com.ministore.common.kafka.TopicRetention;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.config.TopicConfig;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

import static com.ministore.common.kafka.KafkaErrorHandlingAutoConfiguration.DLT_SUFFIX;

/**
 * internal-identity-service's Kafka topics — created by TASK-203.
 *
 * This service had no KafkaConfig until now. It only consumes: audit-events
 * belongs to order-service, which declares it at 3 partitions with 365-day
 * retention, and a consumer that declares its producer's topic can silently
 * create it with the wrong shape — the defect TASK-202 records.
 *
 * A dead-letter topic is the consumer's, so this service owns
 * audit-events.dlt, and with the broker's auto-creation disabled nothing else
 * would create it.
 *
 * THIS DLT MATTERS MORE THAN THE OTHERS. AuditEventListener's comment used to
 * say an unparseable record was "logged and dropped, NEVER rethrown", because a
 * rethrow would stall the partition and cost the audit entries behind it — "a
 * worse loss than the one record we cannot read". That was a real choice
 * between two bad outcomes. Parking is the third: the partition moves on and
 * the record survives. An audit trail that silently discards what it cannot
 * read is the one kind of record where that failure is least acceptable.
 *
 * No @EnableScheduling: this service has no outbox and publishes nothing.
 */
@Configuration
public class KafkaConfig {

    /** Consumed. Produced and declared by order-service since TASK-096. */
    public static final String AUDIT_EVENTS = "audit-events";

    /**
     * ONE PARTITION, against audit-events' 3, and the broker's default
     * retention rather than audit-events' 365 days.
     *
     * Stating the retention choice rather than leaving it implicit: a parked
     * audit record needs to survive long enough to be investigated, not as long
     * as the trail itself, and the real value belongs with the Phase 17 topic
     * provisioning that will create these for a deployment. Pinning it here
     * would be a second place for it to drift.
     *
     * Single consumer, so single owner — unlike order-events.dlt, which both
     * inventory-service and cart-service declare.
     */
    @Bean
    public NewTopic auditEventsDlt() {
        return TopicBuilder.name(AUDIT_EVENTS + DLT_SUFFIX).partitions(1).replicas(1).config(TopicConfig.RETENTION_MS_CONFIG, TopicRetention.forTopic(AUDIT_EVENTS + DLT_SUFFIX)).build();
    }
}
