package com.ministore.inventory.event;

import com.ministore.inventory.config.KafkaConfig;
import com.ministore.inventory.service.OrderReservationResult;
import com.ministore.inventory.service.OrderReservationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * The asynchronous half of checkout. service-communication.md: the stock CHECK
 * is gRPC because the customer is waiting, but the RESERVE is Kafka because "a
 * synchronous reservation would couple order acceptance to inventory's uptime
 * and leave no record to retry if the call timed out mid-write."
 *
 * Nothing publishes to order-events yet — order-service is Phase 9 — so this
 * consumer is written against kafka-events.md's documented payload rather than
 * a running producer.
 *
 * The result events are written to the outbox inside the reservation's own
 * transaction, so this listener publishes nothing itself. Stock held with no
 * event, or an event with no stock held, are both impossible by construction.
 */
@Component
public class OrderEventListener {

    private static final Logger log = LoggerFactory.getLogger(OrderEventListener.class);

    private final ObjectMapper objectMapper;
    private final OrderReservationService reservations;

    public OrderEventListener(ObjectMapper objectMapper, OrderReservationService reservations) {
        this.objectMapper = objectMapper;
        this.reservations = reservations;
    }

    @KafkaListener(topics = KafkaConfig.ORDER_EVENTS, groupId = "inventory-service.order-events")
    public void onOrderEvent(String message) {
        OrderEventEnvelope envelope;
        try {
            envelope = objectMapper.readValue(message, OrderEventEnvelope.class);
        } catch (Exception ex) {
            log.error("Skipping unparseable order event: {}", ex.getMessage());
            return;
        }

        if (!"OrderCreated".equals(envelope.eventType())) {
            log.debug("Ignoring {} — inventory only reserves on OrderCreated", envelope.eventType());
            return;
        }

        OrderPayload order = envelope.payload();
        if (order == null || order.items() == null || order.items().isEmpty()) {
            log.error("Skipping OrderCreated {} with no items", envelope.aggregateId());
            return;
        }

        // Summed, not overwritten. An order listing the same variant on two
        // lines wants both quantities held, and attemptOrder checks each variant
        // once against the total.
        Map<UUID, Integer> lines = new LinkedHashMap<>();
        for (OrderItemPayload item : order.items()) {
            if (item.variantId() == null || item.quantity() <= 0) {
                continue;
            }
            lines.merge(item.variantId(), item.quantity(), Integer::sum);
        }

        if (lines.isEmpty()) {
            log.error("Skipping OrderCreated {} — no usable lines", order.orderId());
            return;
        }

        OrderReservationResult result = reservations.reserveForOrder(order.orderId(), lines);

        if (result.reserved()) {
            log.info("Reserved {} line(s) for order {}", lines.size(), order.orderNumber());
        } else {
            log.info("Reservation failed for order {}: variant {} wanted {} had {} ({})",
                order.orderNumber(), result.failedVariantId(),
                result.requested(), result.available(), result.reason());
        }
    }
}
