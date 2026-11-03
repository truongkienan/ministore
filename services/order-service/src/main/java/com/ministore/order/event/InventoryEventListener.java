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
 * THE ERROR POLICY DIFFERS DELIBERATELY FROM THAT LISTENER, which swallows
 * everything. There, losing one audit record beats stalling a partition and
 * losing the records behind it. Here a lost InventoryReserved means an order
 * never confirms — the customer has paid nothing, the stock is held, and the
 * order sits at PENDING until the reservation timeout releases it. So:
 *
 *   - MALFORMED input is skipped. No retry fixes a payload that cannot be
 *     parsed or an event with no order id, and retrying one forever would stall
 *     every reservation behind it.
 *   - A REDELIVERY is skipped, which is success rather than failure.
 *   - ANYTHING ELSE RETHROWS, so Kafka retries. A database that is briefly down
 *     must not cost an order its confirmation.
 *
 * KNOWN LIMIT: no service in this project configures a DefaultErrorHandler or a
 * dead-letter topic, so a rethrow gets Spring Kafka's default — ten immediate
 * attempts, then the record is logged at ERROR and committed. kafka-events.md
 * specifies a full retry ladder and `inventory-events.dlt`; none of it is built,
 * in any service. That is pre-existing and bigger than this task, and it means a
 * persistently failing saga event is dropped after ten tries with only a log
 * line to show for it.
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
        InventoryEventEnvelope envelope;
        try {
            envelope = objectMapper.readValue(message, InventoryEventEnvelope.class);
        } catch (Exception ex) {
            // Not rethrown: a payload that cannot be parsed cannot be parsed on
            // the tenth attempt either, and retrying it would stall every
            // reservation queued behind it on this partition.
            log.error("Skipping unparseable inventory event: {}", ex.getMessage());
            return;
        }

        String eventType = envelope.eventType();
        if (eventType == null) {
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
