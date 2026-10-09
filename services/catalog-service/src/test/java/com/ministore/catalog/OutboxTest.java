package com.ministore.catalog;

import com.ministore.catalog.domain.Product;
import com.ministore.catalog.domain.ProductStatus;
import com.ministore.catalog.service.ProductEventPublisher;
import com.ministore.catalog.service.ProductService;
import com.ministore.catalog.web.dto.CreateProductRequest;
import com.ministore.catalog.web.dto.ProductResponse;
import com.ministore.catalog.web.dto.VariantRequest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.IllegalTransactionStateException;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The relay is off here (ministore.outbox.relay.enabled=false in the test yml), so
 * rows accumulate and can be asserted on directly. Publishing to a broker is a
 * separate concern tested in OutboxRelayTest.
 */
class OutboxTest extends AbstractIntegrationTest {

    @Autowired
    ProductService products;

    @Autowired
    ProductEventPublisher events;

    private ProductResponse create(String slug, String price) {
        return products.create(new CreateProductRequest(slug, slug, null, "kg",
            List.of(new VariantRequest(slug.toUpperCase(), "bag", new BigDecimal(price),
                "VND", null, null, true))));
    }

    @Test
    void creatingAProductQueuesProductCreated() {
        create("carrot", "45000");

        Map<String, Object> event = jdbc.queryForMap(
            "SELECT event_type, aggregate_type, payload::text AS payload FROM outbox_events");

        assertThat(event.get("event_type")).isEqualTo("ProductCreated");
        assertThat(event.get("aggregate_type")).isEqualTo("Product");
        assertThat(event.get("payload").toString())
            .contains("\"slug\": \"carrot\"")
            .contains("\"status\": \"DRAFT\"")
            // Scale 4, quoted: protobuf and Kafka consumers must not see a float.
            .contains("\"price\": \"45000.0000\"")
            // changedFields is absent on a create, not null.
            .doesNotContain("changedFields");
    }

    @Test
    void eachMutationQueuesItsOwnEvent() {
        ProductResponse product = create("tomato", "30000");
        var variantId = product.variants().get(0).id();

        products.changeStatus(product.id(), ProductStatus.ACTIVE);
        products.updateVariant(product.id(), variantId,
            new VariantRequest("TOMATO", "bag", new BigDecimal("33000"), "VND", null, null, true));
        products.archive(product.id());

        List<Map<String, Object>> rows = jdbc.queryForList(
            "SELECT event_type, payload->>'changedFields' AS changed, payload->>'status' AS status "
                + "FROM outbox_events ORDER BY created_at");

        assertThat(rows).hasSize(4);
        assertThat(rows.get(0)).containsEntry("event_type", "ProductCreated");
        assertThat(rows.get(1)).containsEntry("changed", "[\"status\"]")
            .containsEntry("status", "ACTIVE");
        assertThat(rows.get(2)).containsEntry("changed", "[\"variants\"]");
        assertThat(rows.get(3)).containsEntry("changed", "[\"status\"]")
            .containsEntry("status", "ARCHIVED");
    }

    @Test
    void thePriceChangeIsVisibleInThePayload() {
        ProductResponse product = create("pepper", "20000");
        products.updateVariant(product.id(), product.variants().get(0).id(),
            new VariantRequest("PEPPER", "bag", new BigDecimal("24000"), "VND", null, null, true));

        String payload = jdbc.queryForObject(
            "SELECT payload::text FROM outbox_events WHERE payload->>'changedFields' = '[\"variants\"]'",
            String.class);

        assertThat(payload).contains("\"price\": \"24000.0000\"");
    }

    @Test
    void thePayloadIsRealJsonbNotADoubleEncodedString() {
        create("beet", "12000");

        String type = jdbc.queryForObject(
            "SELECT jsonb_typeof(payload) FROM outbox_events", String.class);
        String slug = jdbc.queryForObject(
            "SELECT payload->>'slug' FROM outbox_events", String.class);

        assertThat(type).isEqualTo("object");
        assertThat(slug).isEqualTo("beet");
    }

    /**
     * Propagation.MANDATORY, which could not be demonstrated by hand because every
     * caller is already transactional. Without it, an event could commit while the
     * product change rolled back — the dual write the outbox exists to prevent.
     */
    @Test
    void thePublisherRefusesToRunOutsideATransaction() {
        Product detached = new Product("Loose", "loose", null, "kg");

        assertThatThrownBy(() -> events.productCreated(detached))
            .isInstanceOf(IllegalTransactionStateException.class);

        Integer rows = jdbc.queryForObject(
            "SELECT count(*) FROM outbox_events", Integer.class);
        assertThat(rows).isZero();
    }

    @Test
    void everyEventStartsUnpublished() {
        create("onion", "8000");

        Integer unpublished = jdbc.queryForObject(
            "SELECT count(*) FROM outbox_events WHERE published_at IS NULL", Integer.class);
        assertThat(unpublished).isEqualTo(1);
    }
}
