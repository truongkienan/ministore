package com.ministore.order.service;

import com.ministore.common.exception.ConflictException;
import com.ministore.common.exception.ResourceNotFoundException;
import com.ministore.order.domain.Order;
import com.ministore.order.domain.OrderStatus;
import com.ministore.order.domain.OrderStatusHistory;
import com.ministore.order.domain.OrderTransition;
import com.ministore.order.domain.OutboxAggregate;
import com.ministore.order.domain.TrackingActor;
import com.ministore.order.event.OrderDeliveredPayload;
import com.ministore.order.event.OrderShippedPayload;
import com.ministore.common.outbox.OutboxEvent;
import com.ministore.common.outbox.OutboxEventRepository;
import com.ministore.order.repository.OrderRepository;
import com.ministore.order.repository.OrderStatusHistoryRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.util.StringJoiner;
import java.util.UUID;

/**
 * The only way an order's status changes, TASK-093.
 *
 * TASK-096's dashboard endpoints, TASK-097's saga and TASK-098's cancellation
 * all go through here. Nothing else calls Order.changeStatusTo — that method
 * performs a transition, this class decides whether one is permitted.
 *
 * "An illegal transition returns 409 and writes no history row" is the expected
 * result, and the SHAPE of transition() is what makes the second half true
 * rather than careful: the guard throws before either write, and both writes
 * share one transaction, so there is no ordering in which a history row survives
 * a rejected change.
 */
@Service
public class OrderStatusService {

    private static final Logger log = LoggerFactory.getLogger(OrderStatusService.class);

    /** `OrderDelivered` on order-events, per kafka-events.md — TASK-103. */
    public static final String ORDER_DELIVERED = "OrderDelivered";

    /** TASK-169. Two services consumed this before anything published it. */
    public static final String ORDER_SHIPPED = "OrderShipped";

    private final OrderRepository orders;
    private final OrderStatusHistoryRepository history;
    private final AuditWriter audit;
    private final OutboxEventRepository outbox;
    private final ObjectMapper objectMapper;

    public OrderStatusService(OrderRepository orders,
                              OrderStatusHistoryRepository history,
                              AuditWriter audit,
                              OutboxEventRepository outbox,
                              ObjectMapper objectMapper) {
        this.orders = orders;
        this.history = history;
        this.audit = audit;
        this.outbox = outbox;
        this.objectMapper = objectMapper;
    }

    /**
     * Moves an order to `to`, recording one history row.
     *
     * @param reason       CUSTOMER-FACING. TASK-095 publishes this verbatim on
     *                     the tracking timeline, so anything passed here is read
     *                     by the customer.
     * @param internalNote STAFF-ONLY, null when there is nothing to say. Never
     *                     reaches a customer-facing endpoint. The two are
     *                     separate parameters rather than one because a single
     *                     field serving both audiences is how a staff note about
     *                     a customer ends up on that customer's tracking page —
     *                     TASK-096 Stage A.
     * @param changedBy an internal user id, or SYSTEM, or CUSTOMER — the schema
     *                  accepts all three because two of them are not ids
     * @return the order, whether it moved or was already there
     * @throws ConflictException if the transition is not permitted
     */
    @Transactional
    public Order transition(UUID orderId,
                            OrderStatus to,
                            String reason,
                            String internalNote,
                            String changedBy) {
        Order order = orders.findById(orderId)
            .orElseThrow(() -> new ResourceNotFoundException("Order", orderId));

        OrderStatus from = order.getStatus();

        // Already there. NOT an error and NOT a second history row — this is the
        // redelivery kafka-events.md describes as "PAID → PAID is a no-op".
        // Returning early rather than falling through to the guard is what keeps
        // a duplicate event from looking like an illegal transition.
        if (OrderTransition.isNoOp(from, to)) {
            log.debug("Order {} is already {}; nothing to do", order.getOrderNumber(), to);
            return order;
        }

        if (!OrderTransition.isAllowed(from, to, order.hasBeenDelivered())) {
            // Thrown BEFORE either write. There is no path where the history row
            // is written and then undone, which is what the expected result
            // asks for.
            log.warn("Refused {} → {} for order {}", from, to, order.getOrderNumber());

            throw new ConflictException("ILLEGAL_STATUS_TRANSITION",
                "An order that is %s cannot become %s.%s"
                    .formatted(from, to, describeAlternatives(from, order.hasBeenDelivered())));
        }

        order.changeStatusTo(to);

        // One row per change, in the same transaction as the change itself. The
        // two cannot disagree: either both commit or the status never moved.
        history.save(new OrderStatusHistory(orderId, from, to, reason, internalNote, changedBy));

        // AUDITED ONLY WHEN A PERSON ON STAFF DID IT, which is a judgement call
        // worth stating. TASK-049 asks for an audit of "order status
        // OVERRIDES", and a saga step or a payment consumer is not an override —
        // order_status_history already records every transition with its actor,
        // so auditing machine transitions would duplicate that table while
        // adding nothing audit_logs is for. The value of audit_logs is the
        // cross-resource question "what did this person do?", and a SYSTEM
        // transition has no person.
        //
        // A customer cancelling their own order is likewise not an override.
        //
        // The check lives HERE rather than in TASK-096's controller so that any
        // future staff path is audited by construction instead of by someone
        // remembering to add the call.
        if (TrackingActor.from(changedBy) == TrackingActor.STAFF) {
            audit.orderStatusChanged(orderId, order.getOrderNumber(),
                from.name(), to.name(), reason, internalNote);
        }

        // OrderDelivered on order-events, in the SAME transaction as the status
        // change and the history row — TASK-103. payment-service consumes it to
        // capture a COD payment, so if this row could commit without the
        // transition (or the reverse) a delivered order could be charged twice
        // or never. The outbox is what makes that impossible.
        //
        // SHIPPED TOO, SINCE TASK-169 - and the comment that used to sit here was
        // right when written and wrong by the time it was read. It said
        // "OrderShipped ... remains unimplemented because nothing consumes it
        // yet", true at TASK-103 and false afterwards: inventory branches
        // `case "OrderShipped" -> ship(order)` to close a shipped order's stock
        // holds, and notification maps it to a despatch notice.
        //
        // The cost of the gap, measured on the containerised stack: a purchase
        // run all the way to DELIVERED left the variant at on_hand=100,
        // reserved=2. The hold was taken and never closed, so stock never
        // actually fell - and orphaned holds accumulate against
        // ck_inventories_reserved_within_stock until that variant can no longer
        // be ordered at all.
        if (to == OrderStatus.SHIPPED) {
            outbox.save(new OutboxEvent(
                OutboxAggregate.ORDER.name(),
                orderId,
                ORDER_SHIPPED,
                objectMapper.writeValueAsString(OrderShippedPayload.of(order))));
        }

        if (to == OrderStatus.DELIVERED) {
            outbox.save(new OutboxEvent(
                OutboxAggregate.ORDER.name(),
                orderId,
                ORDER_DELIVERED,
                objectMapper.writeValueAsString(OrderDeliveredPayload.of(order))));
        }

        log.info("Order {} moved {} → {} by {}", order.getOrderNumber(), from, to, changedBy);

        return order;
    }

    /**
     * Appended to the 409's message so a client is told what WOULD work.
     *
     * An error that says only "no" sends the caller to the source to find the
     * table; this one carries it. Terminal statuses say so explicitly rather
     * than listing nothing, because an empty list reads like a bug.
     */
    private static String describeAlternatives(OrderStatus from, boolean delivered) {
        var allowed = OrderTransition.allowedFrom(from, delivered);

        if (allowed.isEmpty()) {
            return " %s is final.".formatted(from);
        }

        StringJoiner joiner = new StringJoiner(", ");
        allowed.forEach(status -> joiner.add(status.name()));
        return " It can only become: %s.".formatted(joiner);
    }
}
