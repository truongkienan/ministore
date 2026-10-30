package com.ministore.order;

import com.ministore.catalog.grpc.GetVariantsResponse;
import com.ministore.catalog.grpc.VariantDetail;
import com.ministore.common.exception.UpstreamUnavailableException;
import com.ministore.order.client.CartClient;
import com.ministore.order.client.CustomerClient;
import com.ministore.order.client.ProductLookupClient;
import com.ministore.order.client.StockCheckClient;
import com.ministore.order.client.dto.CartLine;
import com.ministore.order.client.dto.CartSnapshot;
import com.ministore.order.client.dto.CustomerAddress;
import com.ministore.order.client.dto.CustomerProfile;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Order creation, TASK-092.
 *
 * The expected result is "one committed order produces exactly one OrderCreated
 * event", so the assertions below count ROWS as much as they read responses —
 * the response cannot tell you whether the outbox row shares the order's
 * transaction.
 *
 * The four upstreams are mocked, as in CheckoutApiTest: this class is about what
 * happens AFTER validation passes. The validation rejections themselves are
 * covered there, and one is repeated here only to prove both endpoints share the
 * same validator rather than having drifted.
 */
@AutoConfigureMockMvc
@org.springframework.test.context.TestPropertySource(properties = {
    // The relay stays OFF here. This class counts outbox rows, and a relay
    // running alongside would be stamping published_at on the rows it asserts
    // about. Port 1 so an accidental send cannot reach the real broker.
    //
    // Set per class because @DynamicPropertySource outranks
    // @TestPropertySource — see AbstractIntegrationTest's Kafka comment.
    "spring.kafka.bootstrap-servers=localhost:1",
    "ministore.outbox.relay.enabled=false"
})
class OrderApiTest extends AbstractIntegrationTest {

    private static final String ORDERS = "/api/v1/orders";

    @Autowired private MockMvc mvc;

    @MockitoBean private CartClient carts;
    @MockitoBean private CustomerClient customers;
    @MockitoBean private ProductLookupClient catalog;
    @MockitoBean private StockCheckClient inventory;

    private final UUID customerId = UUID.randomUUID();
    private final UUID addressId = UUID.randomUUID();
    private final UUID variantId = UUID.randomUUID();
    private final UUID productId = UUID.randomUUID();

    @BeforeEach
    void stubTheHappyPath() {
        given(carts.currentCart()).willReturn(
            new CartSnapshot(List.of(new CartLine(variantId, 2)), List.of(), "VND"));
        given(customers.myProfile()).willReturn(
            new CustomerProfile(customerId, "alice@example.invalid", "Alice Nguyen"));
        given(customers.myAddresses()).willReturn(List.of(address(addressId)));
        given(catalog.getVariants(anyCollection())).willReturn(
            GetVariantsResponse.newBuilder().addVariants(variant("125.5000")).build());
        given(inventory.checkAvailability(any())).willReturn(
            Map.of(variantId.toString(), new StockCheckClient.LineStock(10, true)));
    }

    // ----------------------------------------------------------- the happy path

    @Test
    void creatingAnOrderReturnsTwoOhOneAndTheAllocatedNumber() throws Exception {
        mvc.perform(create("k-1"))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.orderNumber").value(org.hamcrest.Matchers.endsWith("-0001")))
            .andExpect(jsonPath("$.status").value("PENDING"))
            .andExpect(jsonPath("$.totalAmount").value("251.0000"))
            .andExpect(jsonPath("$.lines[0].lineTotal").value("251.0000"))
            .andExpect(jsonPath("$.shippingAddress.wardName")
                .value("DEV Ward Alpha (Ha Noi)"));
    }

    /**
     * THE assertion of this task. One order, one item, one history row, one
     * outbox row — and because they are written in a single transaction, a
     * failure anywhere would have left none of them.
     */
    @Test
    void oneCommittedOrderProducesExactlyOneOrderCreatedEvent() throws Exception {
        mvc.perform(create("k-1")).andExpect(status().isCreated());

        assertThat(count("orders")).isEqualTo(1);
        assertThat(count("order_items")).isEqualTo(1);
        assertThat(count("order_status_history")).isEqualTo(1);
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM outbox_events WHERE event_type = 'OrderCreated'",
            Integer.class)).isEqualTo(1);
    }

    /** null → PENDING, by the customer. Nothing preceded it. */
    @Test
    void theFirstHistoryRowHasNoFromStatus() throws Exception {
        mvc.perform(create("k-1")).andExpect(status().isCreated());

        assertThat(jdbc.queryForObject(
            "SELECT from_status IS NULL FROM order_status_history", Boolean.class)).isTrue();
        assertThat(jdbc.queryForObject(
            "SELECT to_status FROM order_status_history", String.class)).isEqualTo("PENDING");
        assertThat(jdbc.queryForObject(
            "SELECT changed_by FROM order_status_history", String.class)).isEqualTo("CUSTOMER");
    }

    /**
     * The payload must carry every field inventory's OrderItemPayload reads. A
     * renamed field does not fail there — it arrives null and inventory reserves
     * nothing, silently. This asserts the contract rather than trusting it.
     */
    @Test
    void theOutboxPayloadCarriesEveryFieldTheConsumerNeeds() throws Exception {
        mvc.perform(create("k-1")).andExpect(status().isCreated());

        String keys = jdbc.queryForObject("""
            SELECT string_agg(k, ',' ORDER BY k)
            FROM outbox_events, jsonb_object_keys(payload->'items'->0) k
            """, String.class);

        assertThat(keys).isEqualTo(
            "lineTotal,productName,quantity,sku,unitCode,unitPrice,variantId");

        // Money as decimal strings, not numbers — a double cannot hold 0.1.
        assertThat(jdbc.queryForObject(
            "SELECT payload->>'totalAmount' FROM outbox_events", String.class))
            .isEqualTo("251.0000");
    }

    // ------------------------------------------------------------- idempotency

    /**
     * The regression the live run found. The recovery re-READS the order, so its
     * items are a lazy proxy outside any session — and open-in-view is false, as
     * it should be. Without JOIN FETCH on the recovery query this is a 500 with
     * LazyInitializationException, AFTER the recovery has already succeeded.
     *
     * The create path cannot catch it: there, items is the in-memory list
     * addItem() built, never a proxy.
     */
    @Test
    void theSameKeyReturnsTwoHundredAndTheOriginalOrderWithItsLines() throws Exception {
        mvc.perform(create("k-dup")).andExpect(status().isCreated());

        mvc.perform(create("k-dup"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.orderNumber").value(org.hamcrest.Matchers.endsWith("-0001")))
            .andExpect(jsonPath("$.lines.length()").value(1))
            .andExpect(jsonPath("$.lines[0].lineTotal").value("251.0000"));
    }

    @Test
    void aDuplicateSubmitCreatesNothing() throws Exception {
        mvc.perform(create("k-dup")).andExpect(status().isCreated());
        mvc.perform(create("k-dup")).andExpect(status().isOk());
        mvc.perform(create("k-dup")).andExpect(status().isOk());

        assertThat(count("orders")).isEqualTo(1);
        assertThat(count("order_items")).isEqualTo(1);
        assertThat(count("order_status_history")).isEqualTo(1);
        assertThat(count("outbox_events")).isEqualTo(1);

        // The number was allocated once. Three submits consuming three numbers
        // would leave gaps in a sequence support staff read as "orders placed".
        assertThat(jdbc.queryForObject(
            "SELECT max(last_value) FROM order_number_sequence", Integer.class)).isEqualTo(1);
    }

    @Test
    void aDifferentKeyCreatesASecondOrderAndIncrementsTheNumber() throws Exception {
        mvc.perform(create("k-1")).andExpect(status().isCreated());
        mvc.perform(create("k-2"))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.orderNumber").value(org.hamcrest.Matchers.endsWith("-0002")));

        assertThat(count("orders")).isEqualTo(2);
        assertThat(count("outbox_events")).isEqualTo(2);
    }

    /**
     * Scoped per customer, not globally. Two customers presenting the same
     * string must each get their own order — the value is client-supplied, so
     * assuming they generate UUIDs is not a safety argument.
     */
    @Test
    void twoCustomersMayUseTheSameKey() throws Exception {
        UUID other = UUID.randomUUID();

        mvc.perform(create("shared-key")).andExpect(status().isCreated());
        mvc.perform(createAs(other, "shared-key")).andExpect(status().isCreated());

        assertThat(count("orders")).isEqualTo(2);
    }

    @Test
    void aMissingIdempotencyKeyIsRejected() throws Exception {
        mvc.perform(post(ORDERS)
                .with(jwt().jwt(j -> j.subject(customerId.toString())))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(addressId, variantId, "125.5000")))
            .andExpect(status().isBadRequest());

        assertThat(count("orders")).isZero();
    }

    // ---------------------------------------------------- rollback and sharing

    /**
     * A rejected checkout must leave NOTHING — and in particular must not consume
     * an order number. The allocator runs inside the order's transaction for
     * exactly this reason; outside it, every failed checkout would burn a number
     * and the daily sequence would develop gaps nobody could explain.
     */
    @Test
    void aFailedValidationLeavesNoOrderAndConsumesNoNumber() throws Exception {
        given(inventory.checkAvailability(any())).willReturn(
            Map.of(variantId.toString(), new StockCheckClient.LineStock(1, false)));

        mvc.perform(create("k-1"))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("INSUFFICIENT_STOCK"));

        assertThat(count("orders")).isZero();
        assertThat(count("outbox_events")).isZero();
        assertThat(count("order_number_sequence")).isZero();
    }

    /**
     * Proves POST /orders runs the same validator as /checkout/preview rather
     * than a copy that has drifted. One code is enough; the rest are
     * CheckoutApiTest's job.
     */
    @Test
    void creationSharesTheCheckoutValidator() throws Exception {
        mvc.perform(create("k-1", "120.0000"))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("PRICE_CHANGED"));

        assertThat(count("orders")).isZero();
    }

    @Test
    void anUnreachableUpstreamIsFiveOhThreeAndCreatesNothing() throws Exception {
        willThrow(new UpstreamUnavailableException("Stock information is unavailable."))
            .given(inventory).checkAvailability(any());

        mvc.perform(create("k-1")).andExpect(status().isServiceUnavailable());

        assertThat(count("orders")).isZero();
    }

    @Test
    void anUnauthenticatedCreateIsRejected() throws Exception {
        mvc.perform(post(ORDERS)
                .header("Idempotency-Key", "k-1")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(addressId, variantId, "125.5000")))
            .andExpect(status().isUnauthorized());
    }

    // ------------------------------------------------------------- the fixtures

    private Integer count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class);
    }

    private MockHttpServletRequestBuilder create(String key) {
        return create(key, "125.5000");
    }

    private MockHttpServletRequestBuilder create(String key, String expectedPrice) {
        return createAs(customerId, key, expectedPrice);
    }

    private MockHttpServletRequestBuilder createAs(UUID customer, String key) {
        return createAs(customer, key, "125.5000");
    }

    private MockHttpServletRequestBuilder createAs(UUID customer, String key, String price) {
        return post(ORDERS)
            .with(jwt().jwt(j -> j.subject(customer.toString())))
            .header("Idempotency-Key", key)
            .contentType(MediaType.APPLICATION_JSON)
            .content(body(addressId, variantId, price));
    }

    private static String body(UUID address, UUID variant, String unitPrice) {
        return """
            {"addressId":"%s","paymentMethod":"COD",
             "expectedPrices":[{"variantId":"%s","unitPrice":"%s"}]}
            """.formatted(address, variant, unitPrice);
    }

    private VariantDetail variant(String price) {
        return VariantDetail.newBuilder()
            .setVariantId(variantId.toString())
            .setProductId(productId.toString())
            .setSku("PROBE-SKU-1")
            .setProductName("Probe Product One")
            .setVariantName("500g pack")
            .setUnitCode("PACK")
            .setPrice(price)
            .setCurrency("VND")
            .setPurchasable(true)
            .build();
    }

    private static CustomerAddress address(UUID id) {
        return new CustomerAddress(id, "Alice Nguyen", "0900000000", "1 Probe Street",
            900101, "DEV Ward Alpha (Ha Noi)", "Ha Noi", "Vietnam");
    }
}
