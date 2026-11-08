package com.ministore.customerauth.service;

import com.ministore.customerauth.config.KafkaConfig;
import com.ministore.common.outbox.AbstractOutboxRelay;
import com.ministore.common.outbox.OutboxEvent;
import com.ministore.common.outbox.OutboxEventRepository;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/**
 * customer-auth's outbox relay. The polling, publishing, ordering and failure
 * behaviour all live in {@link AbstractOutboxRelay} — TASK-202 — because this
 * service's copy differed from catalog's and inventory's by exactly one
 * line: the topic.
 *
 * @Service and @ConditionalOnProperty stay HERE rather than on the base class.
 * common is not component-scanned by any service, so an annotation up there
 * would never be read; and the property is what keeps the relay switched off
 * during tests, with OutboxRelayTest the only class that turns it on.
 */
@ConditionalOnProperty(name = "ministore.outbox.relay.enabled", havingValue = "true", matchIfMissing = true)
@Service
public class OutboxRelay extends AbstractOutboxRelay {

    public OutboxRelay(OutboxEventRepository outbox,
                       KafkaTemplate<String, String> kafka,
                       ObjectMapper objectMapper) {
        super(outbox, kafka, objectMapper);
    }

    /** Every row this service writes is a customer event. */
    @Override
    protected String topicFor(OutboxEvent event) {
        return KafkaConfig.CUSTOMER_EVENTS;
    }
}
