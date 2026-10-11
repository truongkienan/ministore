package com.ministore.inventory;

import com.ministore.inventory.event.OrderEventListener;
import com.ministore.inventory.service.OrderClosureService;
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
 * TASK-077 — closing an order's holds, by release or by shipment.
 *
 * The two tests that matter most are cancellingAnOrderThatNeverReservedWritesNothing
 * and cancellingDoesNotTouchAnotherOrdersHold. Both send a cancellation whose
 * payload names quantities that were never held, which is the ordinary case
 * whenever order-service cancels because a reservation failed. The second one is
 * the dangerous one: it passes the CHECK constraint, so trusting the payload
 * there would silently resell stock already promised to a live order.
 */
class OrderClosureTest extends AbstractIntegrationTest {

    @Autowired
    OrderEventListener listener;

    @Autowired
    OrderClosureService closures;

    @Test
    void cancellingAnOrderReturnsEveryHold() {
        UUID a = seedStock(100);
        UUID b = seedStock(50);
        String order = UUID.randomUUID().toString();
        listener.onOrderEvent(orderCreated(order, lines(a, 10, b, 4)));

        listener.onOrderEvent(orderCancelled(order, "PAYMENT_FAILED", lines(a, 10, b, 4)));

        assertThat(reservedFor(a)).isZero();
        assertThat(reservedFor(b)).isZero();
        assertThat(onHandFor(a)).isEqualTo(100);
        assertThat(onHandFor(b)).isEqualTo(50);
        assertThat(movementCount(order, "RELEASE")).isEqualTo(2);
    }

    @Test
    void aRedeliveredCancellationChangesNothing() {
        UUID a = seedStock(100);
        String order = UUID.randomUUID().toString();
        listener.onOrderEvent(orderCreated(order, Map.of(a, 10)));
        String cancellation = orderCancelled(order, "PAYMENT_FAILED", Map.of(a, 10));
        listener.onOrderEvent(cancellation);

        listener.onOrderEvent(cancellation);

        assertThat(reservedFor(a)).isZero();
        assertThat(movementCount(order, "RELEASE")).isEqualTo(1);
    }

    /**
     * The commonest cancellation in this system: order-service received
     * InventoryReservationFailed and cancelled. The payload still lists every
     * line, and TASK-076 is all-or-nothing, so nothing is held. Releasing from
     * the payload would drive quantity_reserved to -5 and
     * ck_inventories_reserved_not_negative would kill the transaction.
     */
    @Test
    void cancellingAnOrderThatNeverReservedWritesNothing() {
        List<UUID> variants = seedSorted(2, 100);
        UUID starved = variants.get(1);
        setOnHand(starved, 2);
        String order = UUID.randomUUID().toString();
        listener.onOrderEvent(orderCreated(order, lines(variants.get(0), 5, starved, 99)));
        assertThat(movementCount(order, "RESERVE")).isZero();

        listener.onOrderEvent(
            orderCancelled(order, "OUT_OF_STOCK", lines(variants.get(0), 5, starved, 99)));

        assertThat(reservedFor(variants.get(0))).isZero();
        assertThat(reservedFor(starved)).isZero();
        assertThat(movementCount(order, "RELEASE")).isZero();
    }

    /**
     * The same situation with a live hold on the variant, which is where
     * trusting the payload becomes an oversell rather than an error: releasing
     * 5 against an existing hold of 10 leaves reserved at 5, passes the CHECK
     * constraint, logs nothing, and makes five units sellable twice.
     */
    @Test
    void cancellingDoesNotTouchAnotherOrdersHold() {
        List<UUID> variants = seedSorted(2, 100);
        UUID shared = variants.get(0);
        UUID starved = variants.get(1);
        setOnHand(starved, 2);

        String liveOrder = UUID.randomUUID().toString();
        listener.onOrderEvent(orderCreated(liveOrder, Map.of(shared, 10)));
        assertThat(reservedFor(shared)).isEqualTo(10);

        String doomedOrder = UUID.randomUUID().toString();
        listener.onOrderEvent(orderCreated(doomedOrder, lines(shared, 5, starved, 99)));

        listener.onOrderEvent(
            orderCancelled(doomedOrder, "OUT_OF_STOCK", lines(shared, 5, starved, 99)));

        assertThat(reservedFor(shared)).isEqualTo(10);
        assertThat(onHandFor(shared) - reservedFor(shared)).isEqualTo(90);
        assertThat(movementCount(doomedOrder, "RELEASE")).isZero();
        assertThat(movementCount(liveOrder, "RELEASE")).isZero();
    }

    @Test
    void shippingDropsBothQuantitiesLeavingAvailabilityUnchanged() {
        UUID a = seedStock(100);
        String order = UUID.randomUUID().toString();
        listener.onOrderEvent(orderCreated(order, Map.of(a, 10)));
        int availableWhileHeld = onHandFor(a) - reservedFor(a);

        listener.onOrderEvent(orderShipped(order));

        assertThat(onHandFor(a)).isEqualTo(90);
        assertThat(reservedFor(a)).isZero();
        assertThat(onHandFor(a) - reservedFor(a)).isEqualTo(availableWhileHeld);
        assertThat(movementCount(order, "SHIP")).isEqualTo(1);
    }

    /** Shipped goods cannot be un-shipped. The hold is closed, so there is nothing to give back. */
    @Test
    void cancellingAfterShippingIsRefused() {
        UUID a = seedStock(100);
        String order = UUID.randomUUID().toString();
        listener.onOrderEvent(orderCreated(order, Map.of(a, 10)));
        listener.onOrderEvent(orderShipped(order));

        listener.onOrderEvent(orderCancelled(order, "CUSTOMER_REQUEST", Map.of(a, 10)));

        assertThat(onHandFor(a)).isEqualTo(90);
        assertThat(reservedFor(a)).isZero();
        assertThat(movementCount(order, "RELEASE")).isZero();
    }

    /**
     * The release goes back to the warehouse the RESERVE row names, not to
     * whichever row findFirst() happens to return. With one warehouse the two
     * are the same, which is why this test creates a second — and it is the part
     * of v6.4's known limitation that TASK-077 actually fixed.
     */
    @Test
    void theReleaseGoesBackToTheWarehouseTheHoldCameFrom() {
        UUID second = createWarehouse("SECOND");
        UUID variant = UUID.randomUUID();
        insertStock(variant, defaultWarehouse(), 10, 0);
        insertStock(variant, second, 10, 5);
        String order = UUID.randomUUID().toString();
        insertReserveRow(variant, second, order, 5);

        assertThat(closures.releaseForOrder(UUID.fromString(order))).isEqualTo(1);

        assertThat(reservedAt(variant, second)).isZero();
        assertThat(reservedAt(variant, defaultWarehouse())).isZero();
        assertThat(onHandAt(variant, second)).isEqualTo(10);
        assertThat(onHandAt(variant, defaultWarehouse())).isEqualTo(10);
    }

    /**
     * Neither release nor ship publishes anything — deliberate, per v6.7. There
     * is no InventoryReleased event type, and order-service caused the
     * cancellation, so it is not waiting to be told. Only the reservation's own
     * event is in the outbox at the end.
     */
    @Test
    void noEventIsPublishedOnReleaseOrShip() {
        UUID a = seedStock(100);
        UUID b = seedStock(100);
        String cancelled = UUID.randomUUID().toString();
        String shipped = UUID.randomUUID().toString();
        listener.onOrderEvent(orderCreated(cancelled, Map.of(a, 10)));
        listener.onOrderEvent(orderCreated(shipped, Map.of(b, 10)));

        listener.onOrderEvent(orderCancelled(cancelled, "PAYMENT_FAILED", Map.of(a, 10)));
        listener.onOrderEvent(orderShipped(shipped));

        assertThat(outboxTypes()).containsExactly("InventoryReserved", "InventoryReserved");
    }

    @Test
    void cancellingAnOrderInventoryHasNeverSeenIsANoOp() {
        String unknown = UUID.randomUUID().toString();

        assertThatCode(() ->
            listener.onOrderEvent(orderCancelled(unknown, "CUSTOMER_REQUEST", Map.of())))
            .doesNotThrowAnyException();

        assertThat(closures.releaseForOrder(UUID.fromString(unknown))).isZero();
    }

    /** RELEASE is positive, SHIP negative — signed by effect on sellable stock, v6.4. */
    @Test
    void closingMovementsAreSignedByEffectOnSellableStock() {
        UUID a = seedStock(100);
        UUID b = seedStock(100);
        String cancelled = UUID.randomUUID().toString();
        String shipped = UUID.randomUUID().toString();
        listener.onOrderEvent(orderCreated(cancelled, Map.of(a, 10)));
        listener.onOrderEvent(orderCreated(shipped, Map.of(b, 10)));

        listener.onOrderEvent(orderCancelled(cancelled, "PAYMENT_FAILED", Map.of(a, 10)));
        listener.onOrderEvent(orderShipped(shipped));

        assertThat(quantityOf(cancelled, "RELEASE")).isEqualTo(10);
        assertThat(quantityOf(shipped, "SHIP")).isEqualTo(-10);
    }

    // --- fixtures ------------------------------------------------------------

    private UUID createWarehouse(String code) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO warehouses (id, code, name) VALUES (?, ?, ?)",
            id, code, code + " Warehouse");
        return id;
    }

    private void insertStock(UUID variantId, UUID warehouseId, int onHand, int reserved) {
        jdbc.update("""
            INSERT INTO inventories
                (variant_id, warehouse_id, quantity_on_hand, quantity_reserved, reorder_level)
            VALUES (?, ?, ?, ?, 5)
            """, variantId, warehouseId, onHand, reserved);
    }

    /** A hold the service did not create, so the warehouse can be chosen. */
    private void insertReserveRow(UUID variantId, UUID warehouseId, String orderId, int held) {
        jdbc.update("""
            INSERT INTO inventory_transactions
                (id, variant_id, warehouse_id, type, quantity, reference_type, reference_id)
            VALUES (gen_random_uuid(), ?, ?, 'RESERVE', ?, 'ORDER', ?)
            """, variantId, warehouseId, -held, orderId);
    }

    private int reservedAt(UUID variantId, UUID warehouseId) {
        return jdbc.queryForObject("""
            SELECT quantity_reserved FROM inventories
            WHERE variant_id = ? AND warehouse_id = ?
            """, Integer.class, variantId, warehouseId);
    }

    private int onHandAt(UUID variantId, UUID warehouseId) {
        return jdbc.queryForObject("""
            SELECT quantity_on_hand FROM inventories
            WHERE variant_id = ? AND warehouse_id = ?
            """, Integer.class, variantId, warehouseId);
    }

    private int quantityOf(String orderId, String type) {
        return jdbc.queryForObject("""
            SELECT quantity FROM inventory_transactions
            WHERE reference_id = ? AND type = ?
            """, Integer.class, orderId, type);
    }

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

    // --- messages ------------------------------------------------------------

    private String orderCreated(String orderId, Map<UUID, Integer> lines) {
        String items = lines.entrySet().stream()
            .map(e -> "{\"variantId\":\"" + e.getKey() + "\",\"quantity\":" + e.getValue() + "}")
            .collect(Collectors.joining(","));
        return envelope("OrderCreated", orderId,
            "{\"orderId\":\"" + orderId + "\",\"orderNumber\":\"MS-TEST-0001\","
                + "\"currency\":\"VND\",\"items\":[" + items + "],"
                + "\"placedAt\":\"2026-10-11T10:00:00.000Z\"}");
    }

    /**
     * items carry warehouseId, which OrderItemPayload has no component for.
     * Left in deliberately: tolerating the documented payload is part of what is
     * under test, and nothing here reads those items anyway.
     */
    private String orderCancelled(String orderId, String reason, Map<UUID, Integer> lines) {
        String items = lines.entrySet().stream()
            .map(e -> "{\"variantId\":\"" + e.getKey() + "\","
                + "\"warehouseId\":\"" + defaultWarehouse() + "\","
                + "\"quantity\":" + e.getValue() + "}")
            .collect(Collectors.joining(","));
        return envelope("OrderCancelled", orderId,
            "{\"orderId\":\"" + orderId + "\",\"orderNumber\":\"MS-TEST-0001\","
                + "\"customerEmail\":\"customer@example.com\","
                + "\"reason\":\"" + reason + "\",\"cancelledBy\":\"SYSTEM\","
                + "\"items\":[" + items + "],"
                + "\"cancelledAt\":\"2026-10-11T10:18:04.220Z\"}");
    }

    private String orderShipped(String orderId) {
        return envelope("OrderShipped", orderId,
            "{\"orderId\":\"" + orderId + "\",\"orderNumber\":\"MS-TEST-0001\","
                + "\"customerEmail\":\"customer@example.com\","
                + "\"trackingNumber\":\"VN123456789\",\"carrier\":\"GHN\","
                + "\"shippedAt\":\"2026-10-12T08:00:00.000Z\"}");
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
