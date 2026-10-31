package com.ministore.order.service;

import com.ministore.order.domain.Order;
import com.ministore.order.domain.OrderItem;
import com.ministore.order.domain.OrderStatusHistory;
import com.ministore.order.domain.OutboxAggregate;
import com.ministore.order.domain.OutboxEvent;
import com.ministore.order.event.OrderCreatedPayload;
import com.ministore.order.repository.OrderRepository;
import com.ministore.order.repository.OrderStatusHistoryRepository;
import com.ministore.order.repository.OutboxEventRepository;
import com.ministore.order.web.dto.CheckoutRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.util.UUID;

/**
 * The transaction that creates an order. Everything here commits together or
 * not at all, which is what makes TASK-092's expected result — "one committed
 * order produces exactly one OrderCreated event" — true by construction rather
 * than by care.
 *
 * A SEPARATE BEAN from OrderCreationService, and that is not stylistic.
 * OrderCreationService must catch the unique-index violation and then READ the
 * order that won. A constraint violation marks its transaction rollback-only, so
 * the recovery read cannot happen inside the transaction that failed. Splitting
 * the two puts the catch outside the transactional boundary — and it has to be
 * another bean, because calling a @Transactional method on `this` bypasses the
 * proxy and silently runs with no transaction at all.
 */
@Service
public class OrderWriter {

    private static final Logger log = LoggerFactory.getLogger(OrderWriter.class);

    /**
     * outbox_events.aggregate_type, and from TASK-096 Stage B also the relay's
     * routing key — an ORDER row goes to order-events, an AUDIT row to
     * audit-events. The enum's name() is the same literal "ORDER" this held
     * before, so no migration was needed.
     */
    private static final String AGGREGATE = OutboxAggregate.ORDER.name();

    private final CheckoutValidationService checkout;
    private final OrderNumberAllocator orderNumbers;
    private final OrderRepository orders;
    private final OrderStatusHistoryRepository history;
    private final OutboxEventRepository outbox;
    private final ObjectMapper objectMapper;

    public OrderWriter(CheckoutValidationService checkout,
                       OrderNumberAllocator orderNumbers,
                       OrderRepository orders,
                       OrderStatusHistoryRepository history,
                       OutboxEventRepository outbox,
                       ObjectMapper objectMapper) {
        this.checkout = checkout;
        this.orderNumbers = orderNumbers;
        this.orders = orders;
        this.history = history;
        this.outbox = outbox;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public Order write(UUID customerId, String idempotencyKey, CheckoutRequest request) {

        // Re-priced HERE, not reused from the preview. A quote handed to a
        // client is a number from the past; validating again means the order is
        // priced from catalog as it is at commit, and a price that moved in
        // between is refused rather than silently honoured. This is the reuse
        // TASK-091 was built for.
        CheckoutQuote quote = checkout.validate(customerId, request);

        // Inside this transaction deliberately: a rolled-back order gives its
        // number back instead of leaving a gap, and concurrent callers contend
        // on today's row so each gets a distinct value.
        String orderNumber = orderNumbers.allocate();

        Order order = new Order(
            orderNumber,
            idempotencyKey,
            quote.customerId(),
            quote.customerEmail(),
            quote.customerName(),
            quote.paymentMethod(),
            quote.currency(),
            quote.subtotalAmount(),
            quote.shippingAmount(),
            quote.discountAmount(),
            quote.totalAmount(),
            quote.shippingRecipientName(),
            quote.shippingPhone(),
            quote.shippingLine1(),
            quote.shippingWardName(),
            quote.shippingProvinceName(),
            quote.shippingCountryName(),
            quote.shippingWardCode());

        quote.lines().forEach(line -> order.addItem(new OrderItem(
            line.variantId(),
            line.productId(),
            line.sku(),
            line.productName(),
            line.variantName(),
            line.unitCode(),
            line.unitPrice(),
            line.quantity(),
            line.lineTotal())));

        // saveAndFlush, not save. The payload below needs the id and placedAt,
        // which @UuidGenerator and @PrePersist only assign at persist — building
        // the JSON before the flush would put two nulls on the wire.
        //
        // The flush is also where a duplicate idempotency key fails, so the
        // violation surfaces here rather than at commit, where it would be
        // harder to attribute.
        Order saved = orders.saveAndFlush(order);

        // The first entry of the timeline: nothing preceded PENDING, and only a
        // customer can place an order.
        history.save(OrderStatusHistory.placed(saved.getId()));

        // Same transaction as the order. That is the whole pattern: the order
        // and its event either both exist or neither does.
        outbox.save(new OutboxEvent(
            AGGREGATE,
            saved.getId(),
            "OrderCreated",
            objectMapper.writeValueAsString(OrderCreatedPayload.of(saved))));

        log.info("Order {} created for customer {}, total {} {}",
            saved.getOrderNumber(), customerId, saved.getTotalAmount(), saved.getCurrency());

        return saved;
    }
}
