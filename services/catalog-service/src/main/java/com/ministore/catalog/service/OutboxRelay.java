package com.ministore.catalog.service;

import com.ministore.catalog.config.KafkaConfig;
import com.ministore.catalog.domain.OutboxEvent;
import com.ministore.catalog.event.EventEnvelope;
import com.ministore.catalog.repository.OutboxEventRepository;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Limit;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Polls unpublished rows through the partial index, publishes, stamps published_at.
 *
 * The key is aggregateId — the productId — so every event for one product lands on
 * the same partition and keeps its order. A different key, or none, would let a
 * price change overtake the creation that produced the variant it prices.
 *
 * Sends are synchronous. An async send would let the row be marked published
 * before the broker acknowledged it, which is the one failure the outbox exists to
 * make impossible.
 *
 * The batch stops at the first failure rather than skipping past it, so a broker
 * hiccup cannot reorder events for an aggregate. Everything after the failure is
 * simply retried on the next poll.
 *
 * Delivery is at-least-once by design: a crash after publishing but before the
 * commit re-sends the same rows, which is why every consumer in kafka-events.md
 * is made idempotent by a database constraint.
 */
@ConditionalOnProperty(name = "ministore.outbox.relay.enabled", havingValue = "true", matchIfMissing = true)
@Service
public class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
    private static final int BATCH = 50;
    private static final long SEND_TIMEOUT_SECONDS = 10;

    private final OutboxEventRepository outbox;
    private final KafkaTemplate<String, String> kafka;
    private final ObjectMapper objectMapper;

    public OutboxRelay(OutboxEventRepository outbox,
                       KafkaTemplate<String, String> kafka,
                       ObjectMapper objectMapper) {
        this.outbox = outbox;
        this.kafka = kafka;
        this.objectMapper = objectMapper;
    }

    @Scheduled(fixedDelayString = "${ministore.outbox.poll-interval-ms:1000}")
    @Transactional
    public void publishPending() {
        List<OutboxEvent> pending =
            outbox.findByPublishedAtIsNullOrderByCreatedAtAsc(Limit.of(BATCH));

        if (pending.isEmpty()) {
            return;
        }

        for (OutboxEvent event : pending) {
            try {
                kafka.send(KafkaConfig.PRODUCT_EVENTS,
                        event.getAggregateId().toString(),
                        objectMapper.writeValueAsString(EventEnvelope.of(event)))
                    .get(SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS);

                event.markPublished();
            } catch (Exception ex) {
                log.warn("Outbox relay stopped at {} ({}): {}",
                    event.getId(), event.getEventType(), ex.getMessage());
                return;
            }
        }

        log.info("Published {} outbox event(s)", pending.size());
    }
}
