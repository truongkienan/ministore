package com.ministore.cart.event;

import com.ministore.cart.config.KafkaConfig;
import com.ministore.cart.repository.CartRedisRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * Clears the cart once an order has been committed, TASK-092 Stage D.
 *
 * WHY AN EVENT RATHER THAN A CALL. TASK-092 says "clear the cart only after the
 * order commits", which cannot be done inside the order's transaction — a cart
 * lives in another service, in Redis. The alternative was a best-effort REST
 * call from order-service after commit; that call can fail, leaving a placed
 * order and a full cart with nothing to retry it. The outbox already guarantees
 * this event is delivered at least once, so the durable mechanism that exists is
 * the one used.
 *
 * It also needs no token. The payload carries customerId, and the cart key is
 * derived from it — so unlike every synchronous call into cart-service, this
 * path has no caller to authenticate and nothing to propagate.
 *
 * IDEMPOTENT by nature: clearing an already-empty cart is a Redis DELETE on a
 * missing key. At-least-once delivery therefore needs no dedupe table here,
 * which is not true of inventory's consumer on the same topic.
 *
 * THE COST, stated rather than hidden: the clear is asynchronous, so there is a
 * window — sub-second in practice — between the order committing and the cart
 * emptying. If the customer adds an item inside that window it is cleared too.
 * A synchronous call would narrow the window and introduce a failure mode that
 * loses the clear entirely; this trade was chosen deliberately.
 */
@Component
public class OrderEventListener {

    private static final Logger log = LoggerFactory.getLogger(OrderEventListener.class);

    private final ObjectMapper objectMapper;
    private final CartRedisRepository carts;

    public OrderEventListener(ObjectMapper objectMapper, CartRedisRepository carts) {
        this.objectMapper = objectMapper;
        this.carts = carts;
    }

    @KafkaListener(topics = KafkaConfig.ORDER_EVENTS, groupId = "cart-service.order-events")
    public void onOrderEvent(String message) {
        // NOT CAUGHT, as of TASK-203. A parse failure propagates, and the
        // shared DefaultErrorHandler in common classifies JacksonException as
        // non-retryable and parks the record in order-events.dlt with its
        // original bytes and the failure headers.
        //
        // This replaces a catch that logged and dropped, whose comment read "a
        // rethrow would redeliver the same unparseable message forever and
        // stall every later event on this partition". That was true and is the
        // reason dropping was the better of two bad options — but it discarded
        // a message nobody could then look at. Parking keeps both properties:
        // the partition moves on, and the record survives for inspection.
        OrderEventEnvelope envelope = objectMapper.readValue(message, OrderEventEnvelope.class);

        // Guarded before the comparison rather than with `case null` in a
        // switch: that label is Java 21 and this project targets 17, where a
        // switch over a null String throws instead of reaching default.
        String eventType = envelope.eventType();
        if (eventType == null) {
            log.error("Skipping order event with no eventType");
            return;
        }

        if (!"OrderCreated".equals(eventType)) {
            // Every other order event — Confirmed, Cancelled, Shipped — is
            // nothing to do with the cart. Debug, not warn: ignoring them is
            // correct, and this topic carries all of them.
            log.debug("Ignoring {} — only OrderCreated clears a cart", eventType);
            return;
        }

        OrderPayload order = envelope.payload();
        if (order == null || order.customerId() == null) {
            // Without a customer there is no cart key to build. Deliberately
            // NOT a guess at the guest cart: checkout requires authentication,
            // so an OrderCreated with no customer is a malformed event.
            log.error("Skipping OrderCreated with no customer id");
            return;
        }

        carts.clear(CartRedisRepository.customerKey(order.customerId()));

        log.info("Cleared the cart for customer {} after order {}",
            order.customerId(), order.orderNumber());
    }
}
