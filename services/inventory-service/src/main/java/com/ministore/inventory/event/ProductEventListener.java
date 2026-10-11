package com.ministore.inventory.event;

import com.ministore.inventory.service.InventorySetupService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * inventory-service's first Kafka consumer.
 *
 * Both event types do the same thing: ensure a stock row exists per variant.
 * ProductUpdated carries the full current state, so acting on it makes the
 * consumer convergent — a variant added later, or an event missed entirely,
 * resolves on the next message rather than needing a replay.
 *
 * ARCHIVED is deliberately not acted on. Archiving a product is a catalog
 * decision; the units are still physically in the warehouse, and hiding the row
 * would conceal real stock from whoever has to write it off or ship outstanding
 * orders. Catalog already prevents sale.
 *
 * A malformed or unrecognised message is logged and skipped rather than retried.
 * kafka-events.md classes those as non-retryable — "retrying these wastes time
 * and blocks the partition behind a message that will never succeed." Routing
 * them to a dead-letter topic is TASK-151's job, not this one's.
 */
@Component
public class ProductEventListener {

    private static final Logger log = LoggerFactory.getLogger(ProductEventListener.class);

    private final ObjectMapper objectMapper;
    private final InventorySetupService setup;

    public ProductEventListener(ObjectMapper objectMapper, InventorySetupService setup) {
        this.objectMapper = objectMapper;
        this.setup = setup;
    }

    @KafkaListener(topics = "product-events", groupId = "inventory-service.product-events")
    public void onProductEvent(String message) {
        ProductEventEnvelope envelope;
        try {
            envelope = objectMapper.readValue(message, ProductEventEnvelope.class);
        } catch (Exception ex) {
            log.error("Skipping unparseable product event: {}", ex.getMessage());
            return;
        }

        if (envelope.eventType() == null) {
            log.error("Skipping product event {} with no eventType", envelope.eventId());
            return;
        }

        if (envelope.payload() == null) {
            log.error("Skipping event {} with no payload", envelope.eventId());
            return;
        }

        switch (envelope.eventType()) {
            case "ProductCreated", "ProductUpdated" -> {
                int created = setup.ensureStockRows(envelope.payload());
                log.debug("{} {} -> {} new stock row(s)",
                    envelope.eventType(), envelope.payload().slug(), created);
            }
            default -> log.warn("Ignoring unknown product event type: {}", envelope.eventType());
        }
    }
}
