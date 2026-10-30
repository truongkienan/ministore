package com.ministore.order.service;

import com.ministore.order.config.KafkaConfig;
import com.ministore.order.domain.OutboxEvent;
import com.ministore.order.event.EventEnvelope;
import com.ministore.order.repository.OutboxEventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.domain.Limit;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Publishes what the order transaction committed.
 *
 * Sends are SYNCHRONOUS — .get() with a timeout. An async send would let the row
 * be marked published before it left, so a broker failure would lose the event
 * silently while the database claimed success.
 *
 * At-least-once, not exactly-once. A send that succeeds and then fails to commit
 * re-sends the same rows on the next poll, which is why every consumer in
 * kafka-events.md is required to be idempotent — inventory's reservation is
 * keyed, so a repeat reserves nothing extra.
 *
 * STOPS at the first failure rather than skipping past it. Ordering per
 * aggregate is a guarantee this project makes, and continuing past a stuck event
 * would publish OrderConfirmed before the OrderCreated that must precede it.
 */
@ConditionalOnProperty(name = "ministore.outbox.relay.enabled",
    havingValue = "true", matchIfMissing = true)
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
                // Keyed by aggregate id — the order id — so every event for one
                // order lands on one partition and is read in order.
                kafka.send(KafkaConfig.ORDER_EVENTS,
                        event.getAggregateId().toString(),
                        objectMapper.writeValueAsString(EventEnvelope.of(event)))
                    .get(SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS);

                // The entity is managed, so this UPDATE flushes at commit.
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
