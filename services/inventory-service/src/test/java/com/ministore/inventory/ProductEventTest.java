package com.ministore.inventory;

import com.ministore.inventory.event.ProductEventListener;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * TASK-075 — stock rows arriving from the catalog. This is the only way a
 * variant becomes known to inventory, and the rows arrive at zero: there is no
 * goods-receipt path, which is the gap v6.7 records and the reason every other
 * test class inserts stock directly.
 */
class ProductEventTest extends AbstractIntegrationTest {

    @Autowired
    ProductEventListener listener;

    @Test
    void productCreatedCreatesOneStockRowPerVariantAtZero() {
        UUID product = UUID.randomUUID();
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();

        listener.onProductEvent(productEvent("ProductCreated", product, "ACTIVE",
            variant(first, "SKU-1") + "," + variant(second, "SKU-2")));

        assertThat(stockRowsFor(first)).isEqualTo(1);
        assertThat(stockRowsFor(second)).isEqualTo(1);
        assertThat(onHandFor(first)).isZero();
        assertThat(reservedFor(first)).isZero();
    }

    /**
     * ON CONFLICT DO NOTHING, not an upsert. A replayed ProductCreated carries
     * no stock information, so DO UPDATE would have reset a row holding real
     * units to zero — v6.5.
     */
    @Test
    void aReplayedProductCreatedCreatesNothingAndKeepsStock() {
        UUID product = UUID.randomUUID();
        UUID variant = UUID.randomUUID();
        String message = productEvent("ProductCreated", product, "ACTIVE",
            variant(variant, "SKU-1"));
        listener.onProductEvent(message);
        setOnHand(variant, 40);

        listener.onProductEvent(message);

        assertThat(stockRowsFor(variant)).isEqualTo(1);
        assertThat(onHandFor(variant)).isEqualTo(40);
    }

    /**
     * ProductUpdated carries the full current state, which makes the consumer
     * convergent: a variant added later gets its row, and a consumer that missed
     * an event catches up from the next one instead of needing a replay.
     */
    @Test
    void productUpdatedCreatesRowsForVariantsAddedLater() {
        UUID product = UUID.randomUUID();
        UUID original = UUID.randomUUID();
        UUID added = UUID.randomUUID();
        listener.onProductEvent(productEvent("ProductCreated", product, "ACTIVE",
            variant(original, "SKU-1")));

        listener.onProductEvent(productEvent("ProductUpdated", product, "ACTIVE",
            variant(original, "SKU-1") + "," + variant(added, "SKU-2")));

        assertThat(stockRowsFor(original)).isEqualTo(1);
        assertThat(stockRowsFor(added)).isEqualTo(1);
    }

    /**
     * Archiving is a catalog decision. The units are still physically in the
     * warehouse, and hiding the row would conceal real stock from whoever has to
     * write it off or ship outstanding orders — v6.5. Catalog already prevents
     * sale, so inventory does nothing here on purpose.
     */
    @Test
    void archivingAProductLeavesItsStockUntouched() {
        UUID product = UUID.randomUUID();
        UUID variant = UUID.randomUUID();
        listener.onProductEvent(productEvent("ProductCreated", product, "ACTIVE",
            variant(variant, "SKU-1")));
        setOnHand(variant, 40);

        listener.onProductEvent(productEvent("ProductUpdated", product, "ARCHIVED",
            variant(variant, "SKU-1")));

        assertThat(stockRowsFor(variant)).isEqualTo(1);
        assertThat(onHandFor(variant)).isEqualTo(40);
    }

    /**
     * Unparseable input throws so the error handler parks it in
     * product-events.dlt — TASK-203 inverted this contract. See
     * OrderReservationTest for the reasoning.
     */
    @Test
    void unparseableJsonThrowsSoTheErrorHandlerCanParkIt() {
        org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> listener.onProductEvent("{not json"))
            .isInstanceOf(tools.jackson.core.JacksonException.class);
    }

    /**
     * Needs the eventType guard. Without it the switch throws
     * NullPointerException outside the try, the message escapes the listener,
     * and the error handler retries it ten times before dropping it.
     */
    @Test
    void aProductEventWithNoEventTypeIsSkipped() {
        assertThatCode(() -> listener.onProductEvent("""
            {"eventId":"%s","schemaVersion":1,"aggregateType":"Product",
             "payload":{"productId":"%s","slug":"x","variants":[]}}
            """.formatted(UUID.randomUUID(), UUID.randomUUID())))
            .doesNotThrowAnyException();
    }

    private int stockRowsFor(UUID variantId) {
        return jdbc.queryForObject(
            "SELECT count(*) FROM inventories WHERE variant_id = ?", Integer.class, variantId);
    }

    private static String variant(UUID variantId, String sku) {
        return "{\"variantId\":\"" + variantId + "\",\"sku\":\"" + sku + "\","
            + "\"price\":\"45000.0000\",\"currency\":\"VND\",\"isDefault\":true}";
    }

    private static String productEvent(String eventType, UUID productId,
                                       String status, String variantsJson) {
        return "{\"eventId\":\"" + UUID.randomUUID() + "\","
            + "\"eventType\":\"" + eventType + "\",\"schemaVersion\":1,"
            + "\"occurredAt\":\"2026-10-11T10:00:00.000Z\","
            + "\"aggregateType\":\"Product\",\"aggregateId\":\"" + productId + "\","
            + "\"correlationId\":\"" + UUID.randomUUID() + "\","
            + "\"payload\":{\"productId\":\"" + productId + "\","
            + "\"name\":\"Test Product\",\"slug\":\"test-product\","
            + "\"unitCode\":\"kg\",\"status\":\"" + status + "\","
            + "\"variants\":[" + variantsJson + "]}}";
    }
}
