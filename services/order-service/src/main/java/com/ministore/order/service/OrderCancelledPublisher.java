package com.ministore.order.service;

import com.ministore.order.domain.CancellationReason;
import com.ministore.order.domain.Order;
import com.ministore.order.domain.OutboxAggregate;
import com.ministore.order.domain.OutboxEvent;
import com.ministore.order.event.OrderCancelledPayload;
import com.ministore.order.repository.OutboxEventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/**
 * Queues OrderCancelled in the caller's transaction — TASK-098.
 *
 * ONE class with THREE callers, which is the point. Cancellation happens from
 * the saga when a reservation fails, from the customer's own endpoint, and from
 * TASK-096's dashboard; a cancelled order must emit exactly one OrderCancelled
 * regardless of which. Three call sites each writing their own outbox row is how
 * one of them ends up forgetting, and the symptom would be stock held forever
 * against an order nobody can see.
 *
 * Propagation.MANDATORY, for the reason AuditWriter and
 * InventoryEventPublisher both carry: this must run INSIDE the caller's
 * transaction. A separate one could commit the event while the status change
 * rolled back — releasing stock for an order that is still live — or commit the
 * cancellation with no event, leaving the hold forever. MANDATORY makes a
 * separate transaction a loud failure rather than a silent inconsistency.
 */
@Service
public class OrderCancelledPublisher {

    private static final Logger log = LoggerFactory.getLogger(OrderCancelledPublisher.class);

    public static final String ORDER_CANCELLED = "OrderCancelled";

    private final OutboxEventRepository outbox;
    private final ObjectMapper objectMapper;

    public OrderCancelledPublisher(OutboxEventRepository outbox, ObjectMapper objectMapper) {
        this.outbox = outbox;
        this.objectMapper = objectMapper;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void cancelled(Order order, CancellationReason reason, String cancelledBy) {
        outbox.save(new OutboxEvent(
            OutboxAggregate.ORDER.name(),
            order.getId(),
            ORDER_CANCELLED,
            objectMapper.writeValueAsString(
                OrderCancelledPayload.of(order, reason, cancelledBy))));

        log.info("{} queued for order {} ({} by {})",
            ORDER_CANCELLED, order.getOrderNumber(), reason, cancelledBy);
    }
}
