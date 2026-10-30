package com.ministore.cart;

import com.ministore.cart.event.OrderEventListener;
import com.ministore.cart.repository.CartRedisRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The cart clears itself when an order is created, TASK-092 Stage D.
 *
 * The listener is invoked DIRECTLY with a crafted envelope, as
 * customer-service's CustomerEventTest does. That tests the parsing, the guards
 * and the clearing. What it deliberately does not test is the @KafkaListener
 * wiring itself — topic name, group id, deserializers — which needs a broker;
 * the live run covered that, and stating the gap is better than implying a
 * direct call proves delivery.
 */
class CartClearedOnOrderTest extends AbstractIntegrationTest {

    @Autowired private OrderEventListener listener;
    @Autowired private CartRedisRepository carts;

    private final UUID customerId = UUID.randomUUID();
    private final UUID variantId = UUID.randomUUID();

    @Test
    void anOrderCreatedEventClearsThatCustomersCart() {
        String key = CartRedisRepository.customerKey(customerId);
        carts.setQuantity(key, variantId, 2);
        assertThat(carts.exists(key)).isTrue();

        listener.onOrderEvent(orderCreated(customerId));

        assertThat(carts.exists(key)).isFalse();
    }

    /**
     * At-least-once delivery means this happens. Clearing an empty cart is a
     * Redis DELETE on a missing key, so no dedupe is needed here — unlike
     * inventory's consumer on the same topic, where a repeat would double-reserve
     * if it were not keyed.
     */
    @Test
    void aRedeliveredEventIsHarmless() {
        String key = CartRedisRepository.customerKey(customerId);
        carts.setQuantity(key, variantId, 2);

        listener.onOrderEvent(orderCreated(customerId));
        listener.onOrderEvent(orderCreated(customerId));
        listener.onOrderEvent(orderCreated(customerId));

        assertThat(carts.exists(key)).isFalse();
    }

    @Test
    void anotherCustomersCartIsUntouched() {
        UUID mine = UUID.randomUUID();
        String myKey = CartRedisRepository.customerKey(mine);
        carts.setQuantity(myKey, variantId, 2);

        listener.onOrderEvent(orderCreated(UUID.randomUUID()));

        assertThat(carts.exists(myKey)).isTrue();
    }

    @Test
    void anOrderEventThatIsNotOrderCreatedChangesNothing() {
        String key = CartRedisRepository.customerKey(customerId);
        carts.setQuantity(key, variantId, 2);

        listener.onOrderEvent(envelope("OrderShipped", customerId));

        assertThat(carts.exists(key)).isTrue();
    }

    /**
     * Each guard is a real delivery this consumer must survive without throwing
     * — a rethrow would redeliver the same bad message forever and stall every
     * later event on that partition, including the OrderCreated of an order that
     * did commit.
     */
    @Test
    void malformedEventsAreSkippedRatherThanThrown() {
        String key = CartRedisRepository.customerKey(customerId);
        carts.setQuantity(key, variantId, 2);

        listener.onOrderEvent("not json at all");
        listener.onOrderEvent("{\"payload\":{\"customerId\":\"" + customerId + "\"}}");
        listener.onOrderEvent("{\"eventType\":\"OrderCreated\"}");
        listener.onOrderEvent("{\"eventType\":\"OrderCreated\",\"payload\":{}}");

        // Nothing was cleared: every one of those was refused.
        assertThat(carts.exists(key)).isTrue();
    }

    private static String orderCreated(UUID customerId) {
        return envelope("OrderCreated", customerId);
    }

    private static String envelope(String eventType, UUID customerId) {
        return """
            {"eventId":"%s","eventType":"%s","schemaVersion":1,
             "occurredAt":"2026-01-01T00:00:00Z","aggregateType":"ORDER",
             "aggregateId":"%s","correlationId":null,
             "payload":{"orderId":"%s","orderNumber":"MS-20260101-0001",
                        "customerId":"%s"}}
            """.formatted(UUID.randomUUID(), eventType, UUID.randomUUID(),
            UUID.randomUUID(), customerId);
    }
}
