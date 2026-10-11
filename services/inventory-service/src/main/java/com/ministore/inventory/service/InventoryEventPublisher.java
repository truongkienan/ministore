package com.ministore.inventory.service;

import com.ministore.inventory.domain.OutboxEvent;
import com.ministore.inventory.event.InventoryReservationFailedPayload;
import com.ministore.inventory.event.InventoryReservedPayload;
import com.ministore.inventory.repository.OutboxEventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.UUID;

/**
 * Propagation.MANDATORY is the point: these rows must land in the caller's
 * transaction, never their own. Stock held with no event means order-service
 * never hears and the order hangs with inventory locked against it; an event
 * with no stock held means the opposite. MANDATORY makes a separate transaction
 * a startup error rather than a silent inconsistency.
 *
 * aggregateId is the variantId, because kafka-events.md keys inventory-events
 * by variant — so every event about one variant keeps its order on the topic.
 */
@Service
public class InventoryEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(InventoryEventPublisher.class);
    private static final String AGGREGATE = "Inventory";

    private final OutboxEventRepository outbox;
    private final ObjectMapper objectMapper;

    public InventoryEventPublisher(OutboxEventRepository outbox, ObjectMapper objectMapper) {
        this.outbox = outbox;
        this.objectMapper = objectMapper;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void reserved(UUID orderId, UUID variantId, UUID warehouseId, int quantity) {
        write("InventoryReserved", variantId, new InventoryReservedPayload(
            orderId, variantId, warehouseId, quantity, Instant.now()));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void reservationFailed(UUID orderId, UUID variantId,
                                  int requested, int available, String reason) {
        write("InventoryReservationFailed", variantId, new InventoryReservationFailedPayload(
            orderId, variantId, requested, available, reason));
    }

    private void write(String eventType, UUID variantId, Object payload) {
        outbox.save(new OutboxEvent(
            AGGREGATE, variantId, eventType, objectMapper.writeValueAsString(payload)));
        log.info("{} queued for variant {}", eventType, variantId);
    }
}
