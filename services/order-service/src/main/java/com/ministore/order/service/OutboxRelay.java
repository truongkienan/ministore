package com.ministore.order.service;

import com.ministore.common.outbox.AbstractOutboxRelay;
import com.ministore.common.outbox.OutboxEvent;
import com.ministore.common.outbox.OutboxEventRepository;
import com.ministore.order.config.KafkaConfig;
import com.ministore.order.domain.OutboxAggregate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/**
 * order's outbox relay, and the only one of the four that routes.
 *
 * The polling, publishing, ordering and failure behaviour live in
 * {@link AbstractOutboxRelay} — TASK-202. This service is the reason that class
 * declares topicFor as ABSTRACT rather than taking a single topic name in its
 * constructor: order writes two kinds of row, so the general case already
 * existed here before the extraction, and narrowing to one topic per service
 * would have been a regression.
 *
 * @Service and @ConditionalOnProperty stay HERE rather than on the base class.
 * common is not component-scanned by any service, so an annotation up there
 * would never be read; and the property is what keeps the relay switched off
 * during tests, with OutboxRelayTest the only class that turns it on.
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

    /**
     * Which topic this row belongs on, from its aggregate_type.
     *
     * THROWS on an unrecognised value rather than defaulting to order-events,
     * and that is the whole point of routing here. A default would send an
     * audit record — or anything a future task adds — to a topic where nobody
     * is listening, and the row would be marked published with the data
     * silently gone. Throwing stops the relay instead, which is loud and
     * recoverable: the row stays unpublished and the next poll retries it.
     *
     * Stopping the relay on bad data is the same trade the base class makes for
     * a failed send. A stuck outbox is visible; a lost event is not.
     */
    @Override
    protected String topicFor(OutboxEvent event) {
        OutboxAggregate aggregate;
        try {
            aggregate = OutboxAggregate.valueOf(event.getAggregateType());
        } catch (IllegalArgumentException ex) {
            throw new IllegalStateException(
                "Outbox row " + event.getId() + " has aggregate_type '"
                    + event.getAggregateType() + "', which maps to no topic", ex);
        }

        String topic = KafkaConfig.TOPIC_BY_AGGREGATE.get(aggregate);
        if (topic == null) {
            throw new IllegalStateException(
                "No topic configured for aggregate " + aggregate);
        }
        return topic;
    }
}
