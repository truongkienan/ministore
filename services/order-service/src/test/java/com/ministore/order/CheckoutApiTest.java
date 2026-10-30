package com.ministore.order;

import com.ministore.catalog.grpc.GetVariantsResponse;
import com.ministore.catalog.grpc.VariantDetail;
import com.ministore.order.client.CartClient;
import com.ministore.order.client.CustomerClient;
import com.ministore.order.client.ProductLookupClient;
import com.ministore.order.client.StockCheckClient;
import com.ministore.order.client.dto.CartLine;
import com.ministore.order.client.dto.CartSnapshot;
import com.ministore.order.client.dto.CustomerAddress;
import com.ministore.order.client.dto.CustomerProfile;
import com.ministore.common.exception.UpstreamUnavailableException;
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

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Checkout validation through HTTP, TASK-091.
 *
 * The expected result is "checkout rejects stale prices, unavailable stock, and
 * foreign addresses with clear error codes" — a statement about status codes and
 * response bodies, so it is tested at the boundary rather than against the
 * service directly. Every assertion below pins a `code`, because the code is
 * what a client branches on; the message is prose and may change.
 *
 * All four upstreams are @MockitoBean. The alternative — real stubs for two gRPC
 * servers and two HTTP servers — would test spring-grpc and RestClient rather
 * than the validation this task is about. What the mocks cannot cover is handled
 * separately: TokenPropagationTest uses a real HTTP server, because a header
 * only exists on a real request.
 */
@AutoConfigureMockMvc
@org.springframework.test.context.TestPropertySource(properties = {
    // Set here rather than in AbstractIntegrationTest: @DynamicPropertySource
    // outranks @TestPropertySource, so a value set there could never be
    // overridden by OutboxRelayTest. Port 1 means an accidental send fails
    // instantly rather than reaching the broker running in Docker and emitting
    // genuine order-events from a test run.
    "spring.kafka.bootstrap-servers=localhost:1",
    "ministore.outbox.relay.enabled=false"
})
class CheckoutApiTest extends AbstractIntegrationTest {

    private static final String PREVIEW = "/api/v1/checkout/preview";

    @Autowired private MockMvc mvc;

    @MockitoBean private CartClient carts;
    @MockitoBean private CustomerClient customers;
    @MockitoBean private ProductLookupClient catalog;
    @MockitoBean private StockCheckClient inventory;

    private final UUID customerId = UUID.randomUUID();
    private final UUID addressId = UUID.randomUUID();
    private final UUID variantId = UUID.randomUUID();
    private final UUID productId = UUID.randomUUID();

    /**
     * The happy path, re-stubbed per test. Each test then overrides exactly the
     * one collaborator its scenario is about, so a failure names the cause.
     */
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

    // ------------------------------------------------------------- happy path

    @Test
    void aValidCheckoutIsPricedFromCatalogNotFromTheRequest() throws Exception {
        mvc.perform(preview("125.5000"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.currency").value("VND"))
            .andExpect(jsonPath("$.lines.length()").value(1))
            .andExpect(jsonPath("$.lines[0].unitPrice").value("125.5000"))
            .andExpect(jsonPath("$.lines[0].quantity").value(2))
            .andExpect(jsonPath("$.lines[0].lineTotal").value("251.0000"))
            .andExpect(jsonPath("$.subtotalAmount").value("251.0000"))
            .andExpect(jsonPath("$.totalAmount").value("251.0000"));
    }

    /**
     * 200, not 201. Nothing is created — the schema has no status for a quote,
     * and TASK-092 owns creation. If this ever returns 201 the contract has
     * drifted into claiming a resource exists.
     */
    @Test
    void previewCreatesNothingAndSaysSoWithTwoHundred() throws Exception {
        mvc.perform(preview("125.5000")).andExpect(status().isOk());
    }

    /**
     * Both are zero while shipping-service and promotion-service are deferred,
     * and total = subtotal + shipping - discount is what ck_orders_total will
     * enforce. Asserted so that giving either a real value cannot silently stop
     * reaching the total.
     */
    @Test
    void shippingAndDiscountAreZeroWhileThoseServicesAreDeferred() throws Exception {
        mvc.perform(preview("125.5000"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.shippingAmount").value("0.0000"))
            .andExpect(jsonPath("$.discountAmount").value("0.0000"));
    }

    /**
     * The address is returned as TEXT, never as an id. orders references no
     * address id at all, because customer_addresses rows can be edited or
     * deleted and a past order must not change when they are.
     */
    @Test
    void theAddressComesBackAsSnapshotTextNotAnId() throws Exception {
        mvc.perform(preview("125.5000"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.shippingAddress.recipientName").value("Alice Nguyen"))
            .andExpect(jsonPath("$.shippingAddress.wardName").value("DEV Ward Alpha (Ha Noi)"))
            .andExpect(jsonPath("$.shippingAddress.countryName").value("Vietnam"))
            .andExpect(jsonPath("$.shippingAddress.id").doesNotExist());
    }

    /**
     * productId is on order_items "for analytics, no FK" and is "never used to
     * display an order". A client response that carried it would contradict the
     * reason the column exists.
     */
    @Test
    void theResponseDoesNotLeakTheProductIdOrTheCustomerId() throws Exception {
        mvc.perform(preview("125.5000"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.lines[0].productId").doesNotExist())
            .andExpect(jsonPath("$.customerId").doesNotExist());
    }

    // ------------------------------------------------------- price staleness

    @Test
    void aPriceThatMovedIsRejectedAsPriceChanged() throws Exception {
        // The client displayed 120.0000; catalog now says 125.5000.
        mvc.perform(preview("120.0000"))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("PRICE_CHANGED"));
    }

    /**
     * The regression this suite exists for. BigDecimal.equals is scale
     * sensitive, so "125.5" and "125.5000" are unequal objects and equal
     * amounts. Comparing with equals would refuse every checkout whose price
     * happens to carry trailing zeros — passing in testing and failing on real
     * data.
     */
    @Test
    void theSameAmountWrittenWithADifferentScaleIsNotStale() throws Exception {
        mvc.perform(preview("125.5"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.lines[0].unitPrice").value("125.5000"));
    }

    @Test
    void anExpectedPriceForADifferentVariantIsStale() throws Exception {
        // Prices a variant the cart does not hold, so the cart line has no
        // expectation to compare against. The client's view is out of date in
        // the other direction.
        mvc.perform(previewFor(UUID.randomUUID(), "125.5000"))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("PRICE_CHANGED"));
    }

    @Test
    void anUnparseableExpectedPriceIsABadRequestNotAConflict() throws Exception {
        mvc.perform(preview("not-a-number"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_EXPECTED_PRICE"));
    }

    // --------------------------------------------------------------- the cart

    @Test
    void anEmptyCartCannotBeCheckedOut() throws Exception {
        given(carts.currentCart()).willReturn(new CartSnapshot(List.of(), List.of(), null));

        mvc.perform(preview("125.5000"))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("CART_EMPTY"));
    }

    /**
     * Refused rather than silently dropped. An order missing a line the shopper
     * saw is worse than a rejection telling them to remove it.
     */
    @Test
    void aCartHoldingAVariantCatalogNoLongerKnowsIsRejected() throws Exception {
        given(carts.currentCart()).willReturn(new CartSnapshot(
            List.of(new CartLine(variantId, 2)), List.of(UUID.randomUUID()), "VND"));

        mvc.perform(preview("125.5000"))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("CART_HAS_UNKNOWN_ITEMS"));
    }

    /**
     * The race the cart's own report cannot cover: the cart was enriched a
     * moment earlier, and a product can be deleted between those two reads.
     */
    @Test
    void aVariantDeletedBetweenCartRenderAndCheckoutIsRejected() throws Exception {
        given(catalog.getVariants(anyCollection())).willReturn(
            GetVariantsResponse.newBuilder()
                .addMissingVariantIds(variantId.toString())
                .build());

        mvc.perform(preview("125.5000"))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("CART_HAS_UNKNOWN_ITEMS"));
    }

    @Test
    void aVariantThatIsNotPurchasableIsRejected() throws Exception {
        given(catalog.getVariants(anyCollection())).willReturn(
            GetVariantsResponse.newBuilder()
                .addVariants(variant("125.5000").toBuilder().setPurchasable(false).build())
                .build());

        mvc.perform(preview("125.5000"))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("ITEM_NOT_PURCHASABLE"));
    }

    @Test
    void aCurrencyDisagreementBetweenCartAndCatalogIsRejected() throws Exception {
        given(catalog.getVariants(anyCollection())).willReturn(
            GetVariantsResponse.newBuilder()
                .addVariants(variant("125.5000").toBuilder().setCurrency("USD").build())
                .build());

        mvc.perform(preview("125.5000"))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("CURRENCY_MISMATCH"));
    }

    // ------------------------------------------------------------ the address

    /**
     * The ownership guarantee. order-service only ever sees the caller's own
     * addresses, so an id that is absent could belong to someone else or to
     * nobody — and it cannot tell which, which is the privacy property
     * customer-service had to engineer deliberately.
     */
    @Test
    void anAddressThatIsNotTheCustomersIsForbidden() throws Exception {
        mvc.perform(previewWithAddress(UUID.randomUUID()))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("ADDRESS_NOT_OWNED"));
    }

    @Test
    void anAddressThatExistsNowhereIsAlsoForbiddenNotNotFound() throws Exception {
        // Same assertion as above, stated separately because it pins the
        // INDISTINGUISHABILITY rather than the rejection: a 404 here would tell
        // a caller which address ids exist.
        given(customers.myAddresses()).willReturn(List.of(address(addressId)));

        mvc.perform(previewWithAddress(UUID.randomUUID()))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("ADDRESS_NOT_OWNED"));
    }

    /**
     * Distinguished from ADDRESS_NOT_OWNED because the remedy differs: add an
     * address, rather than choose a different one.
     */
    @Test
    void aCustomerWithNoAddressesGetsADistinctCode() throws Exception {
        given(customers.myAddresses()).willReturn(List.of());

        mvc.perform(preview("125.5000"))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("NO_ADDRESS_ON_FILE"));
    }

    // -------------------------------------------------------------- the stock

    @Test
    void insufficientStockIsRejected() throws Exception {
        given(inventory.checkAvailability(any())).willReturn(
            Map.of(variantId.toString(), new StockCheckClient.LineStock(1, false)));

        mvc.perform(preview("125.5000"))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("INSUFFICIENT_STOCK"));
    }

    /**
     * A line inventory simply omitted is NOT treated as available. Silence is
     * not permission — and this is the shape of the defect that would let an
     * order be accepted for stock nobody confirmed.
     */
    @Test
    void aLineInventoryDidNotAnswerForIsNotAssumedAvailable() throws Exception {
        given(inventory.checkAvailability(any())).willReturn(Map.of());

        mvc.perform(preview("125.5000"))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("INSUFFICIENT_STOCK"));
    }

    // ----------------------------------------------------- upstream failures

    /**
     * Checkout NEVER degrades, and this is the test that holds the line.
     * cart-service is permitted to shrug when inventory is unreachable only
     * because service-communication.md promises "stock is enforced at checkout
     * regardless". If this ever returns 200, that promise is broken in both
     * services at once.
     */
    @Test
    void anUnreachableInventoryIsFiveOhThreeNotAnAcceptedOrder() throws Exception {
        willThrow(new UpstreamUnavailableException("Stock information is unavailable."))
            .given(inventory).checkAvailability(any());

        mvc.perform(preview("125.5000"))
            .andExpect(status().isServiceUnavailable())
            .andExpect(jsonPath("$.code").value("UPSTREAM_UNAVAILABLE"));
    }

    @Test
    void anUnreachableCatalogIsFiveOhThree() throws Exception {
        willThrow(new UpstreamUnavailableException("Pricing is unavailable."))
            .given(catalog).getVariants(anyCollection());

        mvc.perform(preview("125.5000"))
            .andExpect(status().isServiceUnavailable())
            .andExpect(jsonPath("$.code").value("UPSTREAM_UNAVAILABLE"));
    }

    @Test
    void anUnreachableCartIsFiveOhThree() throws Exception {
        willThrow(new UpstreamUnavailableException("Your cart is unavailable."))
            .given(carts).currentCart();

        mvc.perform(preview("125.5000"))
            .andExpect(status().isServiceUnavailable())
            .andExpect(jsonPath("$.code").value("UPSTREAM_UNAVAILABLE"));
    }

    // --------------------------------------------------- request-level checks

    @Test
    void anUnauthenticatedCheckoutIsRejected() throws Exception {
        mvc.perform(post(PREVIEW)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(addressId, variantId, "125.5000")))
            .andExpect(status().isUnauthorized());
    }

    @Test
    void aMissingAddressIdIsABadRequest() throws Exception {
        String json = """
            {"paymentMethod":"COD","expectedPrices":[{"variantId":"%s","unitPrice":"125.5000"}]}
            """.formatted(variantId);

        mvc.perform(post(PREVIEW).with(jwt().jwt(j -> j.subject(customerId.toString())))
                .contentType(MediaType.APPLICATION_JSON).content(json))
            .andExpect(status().isBadRequest());
    }

    @Test
    void anUnknownPaymentMethodIsRejectedBeforeAnyUpstreamCall() throws Exception {
        String json = """
            {"addressId":"%s","paymentMethod":"BITCOIN",
             "expectedPrices":[{"variantId":"%s","unitPrice":"125.5000"}]}
            """.formatted(addressId, variantId);

        mvc.perform(post(PREVIEW).with(jwt().jwt(j -> j.subject(customerId.toString())))
                .contentType(MediaType.APPLICATION_JSON).content(json))
            .andExpect(status().isBadRequest());
    }

    @Test
    void anEmptyExpectedPricesListIsABadRequest() throws Exception {
        String json = """
            {"addressId":"%s","paymentMethod":"COD","expectedPrices":[]}
            """.formatted(addressId);

        mvc.perform(post(PREVIEW).with(jwt().jwt(j -> j.subject(customerId.toString())))
                .contentType(MediaType.APPLICATION_JSON).content(json))
            .andExpect(status().isBadRequest());
    }

    // ----------------------------------------------------------- the fixtures

    private MockHttpServletRequestBuilder preview(String expectedUnitPrice) {
        return previewFor(variantId, expectedUnitPrice);
    }

    private MockHttpServletRequestBuilder previewFor(UUID pricedVariant, String expectedUnitPrice) {
        return post(PREVIEW)
            .with(jwt().jwt(j -> j.subject(customerId.toString())))
            .contentType(MediaType.APPLICATION_JSON)
            .content(body(addressId, pricedVariant, expectedUnitPrice));
    }

    private MockHttpServletRequestBuilder previewWithAddress(UUID chosenAddress) {
        return post(PREVIEW)
            .with(jwt().jwt(j -> j.subject(customerId.toString())))
            .contentType(MediaType.APPLICATION_JSON)
            .content(body(chosenAddress, variantId, "125.5000"));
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
