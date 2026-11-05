package com.ministore.inventory;

import com.ministore.inventory.event.OrderEventListener;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * TASK-076, driven by calling the listener method directly rather than through
 * a broker. What matters here is the JSON-to-database behaviour, and calling
 * the method makes that deterministic — no polling, no timing. That a Kafka
 * message actually reaches this method is proved separately in stage 4.
 *
 * The messages are built against kafka-events.md rather than captured from a
 * producer, because order-service is Phase 9 and does not exist yet.
 */
class OrderReservationTest extends AbstractIntegrationTest {

    @Autowired
    OrderEventListener listener;

    @Test
    void aSingleLineOrderReservesAndPublishesInventoryReserved() {
        UUID variant = seedStock(100);
        String order = UUID.randomUUID().toString();

        listener.onOrderEvent(orderCreated(order, Map.of(variant, 10)));

        assertThat(reservedFor(variant)).isEqualTo(10);
        assertThat(onHandFor(variant)).isEqualTo(100);
        assertThat(movementCount(order, "RESERVE")).isEqualTo(1);
        assertThat(outboxTypes()).containsExactly("InventoryReserved");

        // The documented payload, field by field.
        assertThat(outboxField("InventoryReserved", "orderId")).isEqualTo(order);
        assertThat(outboxField("InventoryReserved", "variantId")).isEqualTo(variant.toString());
        assertThat(outboxField("InventoryReserved", "warehouseId"))
            .isEqualTo(defaultWarehouse().toString());
        assertThat(outboxField("InventoryReserved", "quantity")).isEqualTo("10");
        assertThat(outboxField("InventoryReserved", "reservedAt")).isNotNull();
    }

    /** The V3 regression at the service level: one order, two ledger rows. */
    @Test
    void aMultiLineOrderWritesOneRowPerVariant() {
        UUID a = seedStock(100);
        UUID b = seedStock(50);
        String order = UUID.randomUUID().toString();

        listener.onOrderEvent(orderCreated(order, lines(a, 7, b, 3)));

        assertThat(reservedFor(a)).isEqualTo(7);
        assertThat(reservedFor(b)).isEqualTo(3);
        assertThat(movementCount(order, "RESERVE")).isEqualTo(2);
        assertThat(outboxTypes()).containsExactly("InventoryReserved", "InventoryReserved");
    }

    /**
     * All or nothing, in the hard configuration: the failing line is the one
     * locked LAST, so both earlier lines have already been locked and approved
     * when it fails. Applying as we went would have committed those two for an
     * order that was then rejected — returning normally from a @Transactional
     * method commits, which is the v6.6 defect this structure exists to prevent.
     */
    @Test
    void anOrderFailingOnItsLastLineReservesNothing() {
        List<UUID> variants = seedSorted(3, 100);
        UUID starved = variants.get(2);
        setOnHand(starved, 2);
        String order = UUID.randomUUID().toString();

        listener.onOrderEvent(orderCreated(order,
            lines(variants.get(0), 5, variants.get(1), 5, starved, 99)));

        assertThat(reservedFor(variants.get(0))).isZero();
        assertThat(reservedFor(variants.get(1))).isZero();
        assertThat(reservedFor(starved)).isZero();
        assertThat(movementCount(order, "RESERVE")).isZero();
    }

    @Test
    void aFailedOrderPublishesOneFailureEventNamingTheLine() {
        List<UUID> variants = seedSorted(2, 100);
        UUID starved = variants.get(1);
        setOnHand(starved, 2);
        String order = UUID.randomUUID().toString();

        listener.onOrderEvent(orderCreated(order, lines(variants.get(0), 5, starved, 99)));

        assertThat(outboxTypes()).containsExactly("InventoryReservationFailed");
        assertThat(outboxField("InventoryReservationFailed", "variantId"))
            .isEqualTo(starved.toString());
        assertThat(outboxField("InventoryReservationFailed", "requested")).isEqualTo("99");
        assertThat(outboxField("InventoryReservationFailed", "available")).isEqualTo("2");
        assertThat(outboxField("InventoryReservationFailed", "reason"))
            .isEqualTo("INSUFFICIENT_STOCK");
    }

    @Test
    void aRedeliveredOrderCreatedChangesNothing() {
        UUID a = seedStock(100);
        UUID b = seedStock(50);
        String order = UUID.randomUUID().toString();
        String message = orderCreated(order, lines(a, 7, b, 3));
        listener.onOrderEvent(message);

        listener.onOrderEvent(message);

        assertThat(reservedFor(a)).isEqualTo(7);
        assertThat(reservedFor(b)).isEqualTo(3);
        assertThat(movementCount(order, "RESERVE")).isEqualTo(2);
        assertThat(outboxTypes()).hasSize(2);
    }

    /** One variant on two lines wants both quantities held, not the larger one. */
    @Test
    void theSameVariantOnTwoLinesIsSummed() {
        UUID a = seedStock(100);
        String order = UUID.randomUUID().toString();

        listener.onOrderEvent(orderCreatedRaw(order,
            "{\"variantId\":\"" + a + "\",\"quantity\":4},"
                + "{\"variantId\":\"" + a + "\",\"quantity\":6}"));

        assertThat(reservedFor(a)).isEqualTo(10);
        assertThat(movementCount(order, "RESERVE")).isEqualTo(1);
    }

    @Test
    void anUnknownVariantFailsTheWholeOrder() {
        UUID known = seedStock(100);
        UUID unknown = UUID.randomUUID();
        String order = UUID.randomUUID().toString();

        listener.onOrderEvent(orderCreated(order, lines(known, 5, unknown, 1)));

        assertThat(reservedFor(known)).isZero();
        assertThat(movementCount(order, "RESERVE")).isZero();
        assertThat(outboxField("InventoryReservationFailed", "reason"))
            .isEqualTo("UNKNOWN_VARIANT");
    }

    /**
     * UNPARSEABLE INPUT THROWS, as of TASK-203 — the opposite of what this test
     * asserted before.
     *
     * The throw is how the record reaches order-events.dlt. common's
     * DefaultErrorHandler classifies JacksonException as non-retryable, so it
     * is parked at once rather than retried; previously it was caught here and
     * dropped, which kept the partition moving but discarded the evidence.
     *
     * Note order-events.dlt is shared with cart-service, which consumes the
     * same topic — the consumer-group header is what says which of the two
     * failed.
     */
    @Test
    void unparseableJsonThrowsSoTheErrorHandlerCanParkIt() {
        org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> listener.onOrderEvent("{not json"))
            .isInstanceOf(tools.jackson.core.JacksonException.class);

        assertThat(outboxTypes()).isEmpty();
    }

    /**
     * OrderConfirmed must not touch stock. Confirmation is precisely the moment
     * the hold has to stay in place, which is why v6.7 rejected it as the
     * "order completion" event in favour of OrderShipped.
     */
    @Test
    void orderConfirmedIsIgnored() {
        UUID a = seedStock(100);
        String order = UUID.randomUUID().toString();

        listener.onOrderEvent(envelope("OrderConfirmed", order,
            "{\"orderId\":\"" + order + "\",\"orderNumber\":\"MS-TEST-0001\","
                + "\"confirmedAt\":\"2026-10-11T10:00:00.000Z\"}"));

        assertThat(reservedFor(a)).isZero();
        assertThat(outboxTypes()).isEmpty();
    }

    /** The exact payload kafka-events.md documents, field for field. */
    @Test
    void theFullDocumentedPayloadParses() {
        UUID variant = seedStock(100);
        String order = UUID.randomUUID().toString();

        listener.onOrderEvent(envelope("OrderCreated", order, """
            {
              "orderId": "%s",
              "orderNumber": "MS-20260921-0001",
              "customerId": "3b8d1f04-0000-4000-8000-000000000001",
              "paymentMethod": "PAYPAL",
              "currency": "VND",
              "subtotalAmount": "135000.0000",
              "shippingAmount": "20000.0000",
              "discountAmount": "0.0000",
              "totalAmount": "155000.0000",
              "items": [
                { "variantId": "%s", "sku": "TOM-1KG", "productName": "Organic Tomatoes",
                  "unitCode": "kg", "unitPrice": "45000.0000", "quantity": 3,
                  "lineTotal": "135000.0000" }
              ],
              "placedAt": "2026-09-21T10:15:30.900Z"
            }
            """.formatted(order, variant)));

        assertThat(reservedFor(variant)).isEqualTo(3);
    }

    /**
     * inventory-events is keyed by variantId, not orderId, so every event about
     * one variant keeps its order on the topic. The outbox's aggregate_id is
     * what the relay uses as the key.
     */
    @Test
    void eventsAreKeyedByVariantNotByOrder() {
        UUID variant = seedStock(100);
        String order = UUID.randomUUID().toString();

        listener.onOrderEvent(orderCreated(order, Map.of(variant, 10)));

        String aggregateId = jdbc.queryForObject(
            "SELECT aggregate_id::text FROM outbox_events", String.class);
        assertThat(aggregateId).isEqualTo(variant.toString());
    }

    /**
     * Stock rows in the order attemptOrder locks them — sorted by id. Tests that
     * care which position fails need this, because a line failing first means no
     * other line was ever examined, which is the easy case.
     */
    private List<UUID> seedSorted(int count, int onHand) {
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            ids.add(seedStock(onHand));
        }
        ids.sort(Comparator.naturalOrder());
        return ids;
    }

    private static Map<UUID, Integer> lines(UUID a, int qa, UUID b, int qb) {
        Map<UUID, Integer> map = new LinkedHashMap<>();
        map.put(a, qa);
        map.put(b, qb);
        return map;
    }

    private static Map<UUID, Integer> lines(UUID a, int qa, UUID b, int qb, UUID c, int qc) {
        Map<UUID, Integer> map = lines(a, qa, b, qb);
        map.put(c, qc);
        return map;
    }

    private String orderCreated(String orderId, Map<UUID, Integer> lines) {
        String items = lines.entrySet().stream()
            .map(e -> "{\"variantId\":\"" + e.getKey() + "\",\"quantity\":" + e.getValue() + "}")
            .collect(Collectors.joining(","));
        return orderCreatedRaw(orderId, items);
    }

    private String orderCreatedRaw(String orderId, String itemsJson) {
        return envelope("OrderCreated", orderId,
            "{\"orderId\":\"" + orderId + "\",\"orderNumber\":\"MS-TEST-0001\","
                + "\"currency\":\"VND\",\"items\":[" + itemsJson + "],"
                + "\"placedAt\":\"2026-10-11T10:00:00.000Z\"}");
    }

    private String envelope(String eventType, String orderId, String payloadJson) {
        return "{\"eventId\":\"" + UUID.randomUUID() + "\","
            + "\"eventType\":\"" + eventType + "\",\"schemaVersion\":1,"
            + "\"occurredAt\":\"2026-10-11T10:00:00.000Z\","
            + "\"aggregateType\":\"Order\",\"aggregateId\":\"" + orderId + "\","
            + "\"correlationId\":\"" + UUID.randomUUID() + "\","
            + "\"payload\":" + payloadJson + "}";
    }
}
