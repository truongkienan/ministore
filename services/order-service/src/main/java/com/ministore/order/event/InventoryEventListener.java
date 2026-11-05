package com.ministore.order.event;

import com.ministore.order.config.KafkaConfig;
import com.ministore.order.service.CheckoutSaga;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * order-service's first consumer — TASK-097.
 *
 * NOT @Transactional, delegating to CheckoutSaga which is. That shape exists for
 * a reason this project has paid for twice: a constraint violation marks its
 * transaction rollback-only, so the recovery has to live outside the transaction
 * that failed. Same split as internal-identity's AuditEventListener and
 * ConsumedAuditWriter.
 *
 * THE ERROR POLICY, rewritten by TASK-203 now that a dead-letter topic exists:
 *
 *   - A PARSE FAILURE propagates. The shared DefaultErrorHandler classifies it
 *     non-retryable and parks it in `inventory-events.dlt` immediately, with no
 *     retries. Until TASK-203 this was caught and dropped, which kept the
 *     partition moving at the cost of discarding the evidence.
 *   - A WELL-FORMED MESSAGE THIS CONSUMER HAS NO RULE FOR is skipped, not
 *     parked. `InventoryUpdated` has no order id and is simply not part of the
 *     saga; a DLT that collects those stops being a list of faults.
 *   - A REDELIVERY is skipped, which is success rather than failure.
 *   - ANYTHING ELSE propagates and is RETRIED — 1s, 2s, 4s — then parked. A
 *     database briefly down must not cost an order its confirmation, and a
 *     database down for longer must not cost it silently.
 */
@Component
public class InventoryEventListener {

    private static final Logger log = LoggerFactory.getLogger(InventoryEventListener.class);

    private static final String RESERVED = "InventoryReserved";
    private static final String RESERVATION_FAILED = "InventoryReservationFailed";

    private final CheckoutSaga saga;
    private final ObjectMapper objectMapper;

    public InventoryEventListener(CheckoutSaga saga, ObjectMapper objectMapper) {
        this.saga = saga;
        this.objectMapper = objectMapper;
    }

    @KafkaListener(
        topics = KafkaConfig.INVENTORY_EVENTS,
        groupId = "order-service.inventory-events")
    public void onInventoryEvent(String message) {
        // NOT CAUGHT, as of TASK-203. A parse failure now propagates, and the
        // shared DefaultErrorHandler classifies JacksonException as
        // non-retryable and parks the record in inventory-events.dlt with its
        // original bytes and the failure headers.
        //
        // This replaces a catch that logged and dropped. That was the better of
        // two bad options while no dead-letter topic existed — retrying forever
        // would have stalled every reservation behind it — but it discarded a
        // message nobody could then look at. Parking keeps both properties: the
        // partition moves on, and the record survives.
        InventoryEventEnvelope envelope =
            objectMapper.readValue(message, InventoryEventEnvelope.class);

        String eventType = envelope.eventType();
        if (eventType == null) {
            // Still skipped rather than thrown, and the distinction is
            // deliberate: an envelope with no eventType PARSED fine, so it is a
            // well-formed message this consumer has no rule for — the same
            // category as the `default` branch below. Only genuine failures go
            // to the DLT, or it fills with records that were never faults.
            log.error("Skipping inventory event with no eventType");
            return;
        }

        // Guarded before dispatch, because every path below dereferences both.
        // inventory-events also carries InventoryUpdated, whose payload has no
        // orderId at all — so this is a normal case, not only a malformed one.
        if (envelope.payload() == null || envelope.payload().orderId() == null) {
            log.debug("Ignoring {} — no order id, so not part of the checkout saga", eventType);
            return;
        }

        if (envelope.eventId() == null) {
            // Without an eventId there is nothing to deduplicate against, so
            // recording it risks a duplicate step row that would inflate the
            // reserved count and confirm an order whose stock is not held.
            log.error("Skipping {} for order {} — no eventId to deduplicate on",
                eventType, envelope.payload().orderId());
            return;
        }

        switch (eventType) {
            case RESERVED -> saga.onStockReserved(envelope);
            case RESERVATION_FAILED -> saga.onStockReservationFailed(envelope);
            default -> log.debug("Ignoring {} — not part of the checkout saga", eventType);
        }
    }
}
