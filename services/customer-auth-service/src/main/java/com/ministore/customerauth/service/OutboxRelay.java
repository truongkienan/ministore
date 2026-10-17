package com.ministore.customerauth.service;

import com.ministore.customerauth.config.KafkaConfig;
import com.ministore.customerauth.domain.OutboxEvent;
import com.ministore.customerauth.event.EventEnvelope;
import com.ministore.customerauth.repository.OutboxEventRepository;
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
 * THIRD copy of this class, after catalog and inventory. v6.6 called extraction
 * to common "a real candidate"; three copies and five of JwtDecoderConfig make
 * it overdue. It still belongs in its own task, because moving it means
 * touching three services in one commit — but a fourth copy should not happen.
 *
 * The key is aggregateId, which here is the customerId kafka-events.md
 * specifies, so every event about one customer keeps its order on the topic.
 *
 * Sends are synchronous: an async send could mark a row published before the
 * broker acknowledged it, which is the one failure the outbox exists to
 * prevent. The batch stops at the first failure rather than skipping past it,
 * so a broker hiccup cannot reorder an aggregate's events.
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
                kafka.send(KafkaConfig.CUSTOMER_EVENTS,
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
