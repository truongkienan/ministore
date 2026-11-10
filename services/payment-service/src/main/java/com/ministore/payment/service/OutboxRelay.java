package com.ministore.payment.service;

import com.ministore.common.outbox.AbstractOutboxRelay;
import com.ministore.common.outbox.OutboxEvent;
import com.ministore.common.outbox.OutboxEventRepository;
import com.ministore.payment.config.KafkaConfig;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/**
 * payment-service's outbox relay, and the fifth subclass of the shared one.
 *
 * All of the polling, publishing, ordering and failure behaviour lives in
 * {@link AbstractOutboxRelay} — TASK-202 extracted it after the fourth copy.
 * This service's entire contribution is which topic a row belongs on, and there
 * is only one answer: everything it writes is a payment event.
 *
 * @Service and @ConditionalOnProperty stay HERE rather than on the base class.
 * common is not component-scanned by any service, so an annotation up there
 * would never be read; and the property is what keeps the relay switched off
 * during tests, with the relay test the only class that turns it on.
 */
@ConditionalOnProperty(name = "ministore.outbox.relay.enabled",
    havingValue = "true", matchIfMissing = true)
@Service
public class OutboxRelay extends AbstractOutboxRelay {

    public OutboxRelay(OutboxEventRepository outbox,
                       KafkaTemplate<String, String> kafka,
                       ObjectMapper objectMapper) {
        super(outbox, kafka, objectMapper);
    }

    /** Every row this service writes is a payment event. */
    @Override
    protected String topicFor(OutboxEvent event) {
        return KafkaConfig.PAYMENT_EVENTS;
    }
}
