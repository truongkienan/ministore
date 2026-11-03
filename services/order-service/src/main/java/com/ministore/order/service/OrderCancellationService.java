package com.ministore.order.service;

import com.ministore.common.exception.ConflictException;
import com.ministore.common.exception.ResourceNotFoundException;
import com.ministore.order.domain.CancellationReason;
import com.ministore.order.domain.Order;
import com.ministore.order.domain.OrderStatus;
import com.ministore.order.repository.OrderRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.EnumSet;
import java.util.Set;
import java.util.StringJoiner;
import java.util.UUID;

/**
 * Cancellation by the customer — TASK-098.
 *
 * System cancellation lives in CheckoutSaga, where the failure is detected, and
 * staff cancellation in InternalOrderService. This class is only the customer's
 * path, and it exists separately because the rule it enforces is NARROWER than
 * the state machine's.
 */
@Service
public class OrderCancellationService {

    private static final Logger log = LoggerFactory.getLogger(OrderCancellationService.class);

    /**
     * WHAT A CUSTOMER MAY CANCEL, and it is deliberately smaller than
     * OrderTransition's set.
     *
     * The state machine permits PROCESSING → CANCELLED, and that edge is real —
     * TASK-096's dashboard uses it when staff decide to stop an order. But
     * PROCESSING means the warehouse is picking, and letting a customer halt
     * that from the storefront turns a physical operation into a race with a
     * button. So the customer stops at CONFIRMED, and PROCESSING becomes a
     * conversation with support, who have the dashboard.
     *
     * This belongs HERE and not in OrderTransition. The state machine answers
     * "is this transition legal"; who may ask for it is an authorisation
     * question, and encoding it in the machine would make the dashboard's own
     * legitimate PROCESSING → CANCELLED illegal too.
     *
     * SHIPPED and DELIVERED are refused by the machine itself, per
     * distributed-transactions.md: "Returns are a separate business process, out
     * of scope."
     */
    private static final Set<OrderStatus> CUSTOMER_CANCELLABLE =
        EnumSet.of(OrderStatus.PENDING, OrderStatus.PAID, OrderStatus.CONFIRMED);

    private final OrderQueryService orders;
    private final OrderStatusService statuses;
    private final OrderCancelledPublisher events;

    /**
     * For the STAFF path only, which is not scoped by customer.
     *
     * OrderQueryService is not used for it, deliberately: its class comment says
     * "every method takes the customer id and scopes the query by it", and
     * adding an unscoped read there would make that false for the one caller
     * that must not be scoped. The separation is the same one TASK-096 drew
     * between OrderQueryService and InternalOrderService.
     */
    private final OrderRepository anyOrder;

    public OrderCancellationService(OrderQueryService orders,
                                    OrderStatusService statuses,
                                    OrderCancelledPublisher events,
                                    OrderRepository anyOrder) {
        this.orders = orders;
        this.statuses = statuses;
        this.events = events;
        this.anyOrder = anyOrder;
    }

    /**
     * Cancels one of the caller's own orders.
     *
     * @param prose the customer's own words, published verbatim on their
     *              tracking timeline. Their own text returning to them, so there
     *              is no leak here — unlike a staff note, which is why TASK-096
     *              Stage A split those apart. Null when they gave no reason.
     * @throws com.ministore.common.exception.ForbiddenException if the order is
     *         not theirs, or does not exist — indistinguishable by design
     * @throws ConflictException if the status does not permit it
     */
    @Transactional
    public Order cancelMine(UUID customerId, UUID orderId, String prose) {
        // Ownership first, and it reuses findMine rather than re-deriving the
        // rule — one rule, one query, as TASK-095 established.
        Order order = orders.findMine(customerId, orderId);

        if (!CUSTOMER_CANCELLABLE.contains(order.getStatus())) {
            log.info("Customer {} cannot cancel order {} while it is {}",
                customerId, order.getOrderNumber(), order.getStatus());

            throw new ConflictException("ORDER_NOT_CANCELLABLE", message(order.getStatus()));
        }

        statuses.transition(orderId, OrderStatus.CANCELLED,
            prose == null || prose.isBlank() ? "Cancelled at your request." : prose.trim(),
            null, "CUSTOMER");

        // Same transaction as the status change — MANDATORY enforces it. The
        // order either becomes CANCELLED with its event queued, or neither.
        events.cancelled(order, CancellationReason.CUSTOMER_REQUESTED, "CUSTOMER");

        return order;
    }

    /**
     * Cancels any order on a staff member's instruction — TASK-098, closing a
     * gap TASK-096 left.
     *
     * TASK-096's PATCH /status route goes straight through OrderStatusService,
     * so a staff cancellation set the status and published NOTHING. Inventory
     * never heard, and the stock stayed held against an order that no longer
     * existed as far as anyone could see — recoverable only by hand, and
     * invisible until someone wondered why a variant was short. The customer and
     * saga paths both published; this one was the odd case out, which is exactly
     * the "three call sites, one forgets" failure OrderCancelledPublisher's
     * comment describes.
     *
     * NOT scoped by CUSTOMER_CANCELLABLE. A staff member may cancel a PROCESSING
     * order — that is the whole reason the customer's set is narrower — and the
     * state machine still refuses SHIPPED and DELIVERED, so the floor holds
     * without a second rule here.
     *
     * @Transactional, unlike InternalOrderService.changeStatus, because the
     * status change and the event must commit together. That is why this lives
     * here rather than being inlined there.
     */
    @Transactional
    public Order cancelByStaff(UUID orderId, String reason, String internalNote, String actor) {
        Order order = anyOrder.findById(orderId)
            .orElseThrow(() -> new ResourceNotFoundException("Order", orderId));

        statuses.transition(orderId, OrderStatus.CANCELLED,
            reason == null || reason.isBlank()
                ? "This order has been cancelled." : reason.trim(),
            internalNote, actor);

        events.cancelled(order, CancellationReason.STAFF_DECISION, actor);

        log.info("Order {} cancelled by internal user {}", order.getOrderNumber(), actor);

        return order;
    }

    /**
     * Says what to do instead, rather than only "no".
     *
     * An already-cancelled order gets its own sentence: "you cannot cancel this"
     * is confusing when the thing the caller wants has already happened.
     */
    private static String message(OrderStatus status) {
        if (status == OrderStatus.CANCELLED) {
            return "This order is already cancelled.";
        }
        if (status == OrderStatus.SHIPPED || status == OrderStatus.DELIVERED) {
            return "This order has already %s and can no longer be cancelled. "
                .formatted(status == OrderStatus.SHIPPED ? "shipped" : "been delivered")
                + "Contact support to arrange a return.";
        }

        StringJoiner joiner = new StringJoiner(", ");
        CUSTOMER_CANCELLABLE.forEach(s -> joiner.add(s.name()));
        return "An order that is %s cannot be cancelled from your account. ".formatted(status)
            + "Contact support, who can still cancel it. "
            + "Self-service cancellation is available while an order is: %s.".formatted(joiner);
    }
}
