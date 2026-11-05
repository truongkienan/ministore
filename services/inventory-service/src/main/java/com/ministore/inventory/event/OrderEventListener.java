package com.ministore.inventory.event;

import com.ministore.inventory.config.KafkaConfig;
import com.ministore.inventory.service.OrderClosureService;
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
 * Three of order-events' six event types matter here, and the reservation
 * lifecycle closes with them: OrderCreated holds stock, OrderCancelled gives it
 * back, OrderShipped turns the hold into a real reduction. OrderConfirmed is
 * ignored on purpose — the order being accepted is exactly when stock must stay
 * held — and OrderDelivered is after the units are long gone.
 *
 * PaymentFailed is NOT consumed, and inventory subscribes to no payment topic.
 * kafka-events.md lists payment-events' consumers as order-service and
 * notification-service, defines no inventory-service.payment-events group, and
 * its own OrderCancelled example carries reason "PAYMENT_FAILED" — the payment
 * path reaches inventory as a cancellation, already translated. PaymentFailed
 * also carries no items, so there would be nothing in it to release.
 *
 * Nothing publishes to order-events yet — order-service is Phase 9 — so this
 * consumer is written against kafka-events.md's documented payloads rather than
 * a running producer.
 */
@Component
public class OrderEventListener {

    private static final Logger log = LoggerFactory.getLogger(OrderEventListener.class);

    private final ObjectMapper objectMapper;
    private final OrderReservationService reservations;
    private final OrderClosureService closures;

    public OrderEventListener(ObjectMapper objectMapper,
                              OrderReservationService reservations,
                              OrderClosureService closures) {
        this.objectMapper = objectMapper;
        this.reservations = reservations;
        this.closures = closures;
    }

    @KafkaListener(topics = KafkaConfig.ORDER_EVENTS, groupId = "inventory-service.order-events")
    public void onOrderEvent(String message) {
        // Not caught, as of TASK-203: a parse failure is parked in
        // order-events.dlt rather than dropped. See cart-service's
        // OrderEventListener for the reasoning — and note that cart-service
        // consumes this same topic, so both services park into one
        // order-events.dlt and are told apart by the consumer-group header.
        OrderEventEnvelope envelope = objectMapper.readValue(message, OrderEventEnvelope.class);

        // Guarded before the switch rather than with `case null` inside it:
        // that label is Java 21, and on 17 a switch over a null String throws
        // NullPointerException rather than falling to default.
        String eventType = envelope.eventType();
        if (eventType == null) {
            log.error("Skipping order event with no eventType");
            return;
        }

        OrderPayload order = envelope.payload();
        if (order == null || order.orderId() == null) {
            log.error("Skipping {} with no order id", eventType);
            return;
        }

        switch (eventType) {
            case "OrderCreated" -> reserve(order);
            case "OrderCancelled" -> release(order);
            case "OrderShipped" -> ship(order);
            default -> log.debug("Ignoring {} — not part of the reservation lifecycle", eventType);
        }
    }

    private void reserve(OrderPayload order) {
        if (order.items() == null || order.items().isEmpty()) {
            log.error("Skipping OrderCreated {} with no items", order.orderId());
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

    /**
     * The payload's items are not consulted. They say what was ordered, not what
     * was held — and the commonest cancellation in this system is one caused by
     * a reservation that failed, where nothing is held at all.
     */
    private void release(OrderPayload order) {
        int closed = closures.releaseForOrder(order.orderId());

        if (closed == 0) {
            log.info("Nothing to release for order {} — no open holds "
                    + "(the reservation failed, or an earlier delivery closed them)",
                order.orderNumber());
        } else {
            log.info("Released {} hold(s) for order {} ({})",
                closed, order.orderNumber(), order.reason());
        }
    }

    private void ship(OrderPayload order) {
        int closed = closures.shipForOrder(order.orderId());

        if (closed == 0) {
            log.info("Nothing to ship for order {} — no open holds", order.orderNumber());
        } else {
            log.info("Shipped {} hold(s) for order {}", closed, order.orderNumber());
        }
    }
}
