package com.ministore.cart;

import com.ministore.cart.client.ProductLookupClient;
import com.ministore.catalog.grpc.GetVariantsResponse;
import com.ministore.catalog.grpc.VariantDetail;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import com.ministore.cart.client.StockCheckClient;
import com.ministore.inventory.grpc.LineAvailability;

import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.hamcrest.Matchers.nullValue;

/**
 * Cart behaviour against real Redis, TASK-084.
 *
 * ProductLookupClient is mocked rather than reached: its own gRPC path is already
 * covered by ServiceTokenFlowTest, and the only reason this service calls catalog
 * is the currency rule — so what matters here is how cart REACTS to an answer,
 * not that the call works.
 *
 * Authentication uses the jwt() post-processor, which populates the security
 * context directly and bypasses the JwtDecoder. That is deliberate: the subject
 * is all these endpoints read. It does leave cart-service's decoder untested —
 * a TASK-082 gap, since no cart test existed before this one.
 */
@AutoConfigureMockMvc
class CartApiTest extends AbstractIntegrationTest {

    private static final String CART = "/api/v1/cart";

    @Autowired private MockMvc mvc;

    @MockitoBean private ProductLookupClient catalog;
    @MockitoBean private StockCheckClient inventory;

    private final UUID customer = UUID.randomUUID();
    private final UUID variant = UUID.randomUUID();

    @Test
    void aCallWithNoCustomerTokenIsRefused() throws Exception {
        // permitAll on the path, so Spring lets it through — the service refuses.
        // Guest carts arrive in TASK-086; until then this is an error, not anonymity.
        mvc.perform(get(CART))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("AUTHENTICATION_REQUIRED"));
    }

    @Test
    void anEmptyCartHasNoCurrencyAndAcceptsAnything() throws Exception {
        mvc.perform(get(CART).with(asCustomer(customer)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.lines").isEmpty())
            .andExpect(jsonPath("$.currency").doesNotExist())
            .andExpect(jsonPath("$.lineCount").value(0))
            .andExpect(jsonPath("$.totalQuantity").value(0));
    }

    @Test
    void addingAnItemCreatesTheCartAndFixesItsCurrency() throws Exception {
        catalogReturns(variant, "VND", true);

        mvc.perform(addItem(variant, 2).with(asCustomer(customer)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.currency").value("VND"))
            .andExpect(jsonPath("$.lines[0].variantId").value(variant.toString()))
            .andExpect(jsonPath("$.lines[0].quantity").value(2))
            .andExpect(jsonPath("$.totalQuantity").value(2));
    }

    /**
     * The documented behaviour: "add to cart" pressed twice means two. HSET
     * overwriting would silently discard the first press.
     */
    @Test
    void addingTheSameVariantAgainAddsToTheQuantity() throws Exception {
        catalogReturns(variant, "VND", true);

        mvc.perform(addItem(variant, 2).with(asCustomer(customer)));
        mvc.perform(addItem(variant, 3).with(asCustomer(customer)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.lines[0].quantity").value(5))
            .andExpect(jsonPath("$.lineCount").value(1));
    }

    @Test
    void aSecondCurrencyIsRefused() throws Exception {
        catalogReturns(variant, "VND", true);
        mvc.perform(addItem(variant, 1).with(asCustomer(customer)));

        UUID dollarVariant = UUID.randomUUID();
        catalogReturns(dollarVariant, "USD", true);

        mvc.perform(addItem(dollarVariant, 1).with(asCustomer(customer)))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("CURRENCY_MISMATCH"));

        // Re-stub before the read. Since TASK-085 the GET enriches every line
        // through catalog, so the mock must return what is actually in the cart —
        // the dollar stub from above would make the VND line look unknown.
        catalogReturns(variant, "VND", true);

        // The refusal left the cart alone.
        mvc.perform(get(CART).with(asCustomer(customer)))
            .andExpect(jsonPath("$.lineCount").value(1))
            .andExpect(jsonPath("$.currency").value("VND"));
    }

    @Test
    void anUnpurchasableVariantIsRefused() throws Exception {
        catalogReturns(variant, "VND", false);

        mvc.perform(addItem(variant, 1).with(asCustomer(customer)))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("VARIANT_NOT_PURCHASABLE"));
    }

    /**
     * catalog reports an unknown variant in missing_variant_ids rather than as an
     * error, so this is a 404 about the variant and not a failed call.
     */
    @Test
    void anUnknownVariantIsNotFound() throws Exception {
        given(catalog.getVariants(any())).willReturn(
            GetVariantsResponse.newBuilder().addMissingVariantIds(variant.toString()).build());

        mvc.perform(addItem(variant, 1).with(asCustomer(customer)))
            .andExpect(status().isNotFound());
    }

    @Test
    void updatingAQuantityToZeroIsRejectedRatherThanRemovingTheLine() throws Exception {
        catalogReturns(variant, "VND", true);
        mvc.perform(addItem(variant, 2).with(asCustomer(customer)));

        mvc.perform(patch(CART + "/items/" + variant)
                .with(asCustomer(customer))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"quantity\":0}"))
            .andExpect(status().isBadRequest());

        // Still there, unchanged. DELETE is how a line is removed.
        mvc.perform(get(CART).with(asCustomer(customer)))
            .andExpect(jsonPath("$.lines[0].quantity").value(2));
    }

    @Test
    void updatingALineThatIsNotInTheCartIsNotFound() throws Exception {
        mvc.perform(patch(CART + "/items/" + variant)
                .with(asCustomer(customer))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"quantity\":3}"))
            .andExpect(status().isNotFound());
    }

    @Test
    void removingALineReturnsTheRemainingCart() throws Exception {
        catalogReturns(variant, "VND", true);
        mvc.perform(addItem(variant, 2).with(asCustomer(customer)));

        mvc.perform(delete(CART + "/items/" + variant).with(asCustomer(customer)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.lines").isEmpty())
            .andExpect(jsonPath("$.totalQuantity").value(0));
    }

    @Test
    void clearingReturnsNoContentAndLeavesNoKey() throws Exception {
        catalogReturns(variant, "VND", true);
        mvc.perform(addItem(variant, 2).with(asCustomer(customer)));

        mvc.perform(delete(CART).with(asCustomer(customer)))
            .andExpect(status().isNoContent());

        assertThat(redis.hasKey("cart:customer:" + customer)).isFalse();
    }

    /**
     * Ownership by construction. There is no cart id in any path, so this cannot
     * be a check that someone forgot to write — the API offers no way to name
     * another shopper's cart.
     */
    @Test
    void twoCustomersCartsAreIndependent() throws Exception {
        UUID other = UUID.randomUUID();
        catalogReturns(variant, "VND", true);

        mvc.perform(addItem(variant, 4).with(asCustomer(customer)));

        mvc.perform(get(CART).with(asCustomer(other)))
            .andExpect(jsonPath("$.lines").isEmpty());

        mvc.perform(get(CART).with(asCustomer(customer)))
            .andExpect(jsonPath("$.lines[0].quantity").value(4));
    }

    @Test
    void everyWriteAppliesTheNinetyDaySlidingTtl() throws Exception {
        catalogReturns(variant, "VND", true);
        mvc.perform(addItem(variant, 1).with(asCustomer(customer)));

        // Asserted in SECONDS with a window, not in days.
        //
        // getExpire(key, TimeUnit.DAYS) truncates: P90D is 7,776,000 seconds, a
        // second elapses between the write and this read, and 7,775,999 / 86,400
        // is 89. The TTL was right and the assertion was wrong — any unit coarser
        // than the elapsed time will read one short.
        Long ttl = redis.getExpire("cart:customer:" + customer, TimeUnit.SECONDS);

        assertThat(ttl)
            .isGreaterThan(java.time.Duration.ofDays(89).toSeconds())
            .isLessThanOrEqualTo(java.time.Duration.ofDays(90).toSeconds());
    }

    /**
     * A read must NOT extend the life of an abandoned cart. Expiry is a sliding
     * window on writes only — touch() is private and called from the write paths
     * alone, and this is what holds that true.
     */
    @Test
    void aReadDoesNotExtendTheTtl() throws Exception {
        catalogReturns(variant, "VND", true);
        mvc.perform(addItem(variant, 1).with(asCustomer(customer)));

        String key = "cart:customer:" + customer;
        redis.expire(key, java.time.Duration.ofSeconds(100));

        mvc.perform(get(CART).with(asCustomer(customer)))
            .andExpect(status().isOk());

        Long ttl = redis.getExpire(key, TimeUnit.SECONDS);
        assertThat(ttl).isLessThanOrEqualTo(100L).isGreaterThan(90L);
    }

    /**
     * Inverts the TASK-084 test of the same shape. v8.0 decided totals were
     * quantity-only because the cart stores no price and coupling the read path
     * to catalog belonged to TASK-085. This is TASK-085, so money is now
     * expected — and as decimal STRINGS, since a JSON number is a double in most
     * clients and a double cannot represent money exactly.
     */
    @Test
    void theResponseCarriesMoneyAsDecimalStrings() throws Exception {
        catalogReturns(variant, "VND", true);

        mvc.perform(addItem(variant, 3).with(asCustomer(customer)))
            .andExpect(jsonPath("$.lines[0].unitPrice").value("10.00"))
            .andExpect(jsonPath("$.lines[0].lineTotal").value("30.0000"))
            .andExpect(jsonPath("$.total").value("30.0000"))
            .andExpect(jsonPath("$.totalQuantity").value(3))
            .andExpect(jsonPath("$.currency").value("VND"));
    }

    @Test
    void aLineCarriesProductDetailAndItsImage() throws Exception {
        catalogReturns(variant, "VND", true);

        mvc.perform(addItem(variant, 1).with(asCustomer(customer)))
            .andExpect(jsonPath("$.lines[0].productName").value("Test Product"))
            .andExpect(jsonPath("$.lines[0].sku").value("SKU-1"))
            .andExpect(jsonPath("$.lines[0].unitCode").value("kg"))
            .andExpect(jsonPath("$.lines[0].imageUrl").value("https://img.test/1.jpg"))
            .andExpect(jsonPath("$.lines[0].imageAlt").value("A test product"))
            .andExpect(jsonPath("$.lines[0].purchasable").value(true));
    }

    /**
     * The asymmetry this task introduced. catalog unreachable is a 503; inventory
     * unreachable is a served cart with availability omitted. An empty map from
     * StockCheckClient means "could not ask", never "nothing available".
     */
    @Test
    void anUnreachableInventoryStillServesTheCartWithoutAvailability() throws Exception {
        catalogReturns(variant, "VND", true);
        given(inventory.check(any())).willReturn(Map.of());

        mvc.perform(addItem(variant, 2).with(asCustomer(customer)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.availabilityKnown").value(false))
            .andExpect(jsonPath("$.lines[0].available").value(nullValue()))
            .andExpect(jsonPath("$.lines[0].sufficient").value(nullValue()))
            // The parts that do not depend on inventory are all still there.
            .andExpect(jsonPath("$.lines[0].unitPrice").value("10.00"))
            .andExpect(jsonPath("$.total").value("20.0000"));
    }

    @Test
    void anAnsweringInventoryPopulatesAvailabilityPerLine() throws Exception {
        catalogReturns(variant, "VND", true);
        inventoryReports(variant, 2, 7, true);

        mvc.perform(addItem(variant, 2).with(asCustomer(customer)))
            .andExpect(jsonPath("$.availabilityKnown").value(true))
            .andExpect(jsonPath("$.lines[0].available").value(7))
            .andExpect(jsonPath("$.lines[0].sufficient").value(true));
    }

    @Test
    void anInsufficientLineIsFlaggedButTheCartStillRenders() throws Exception {
        catalogReturns(variant, "VND", true);
        inventoryReports(variant, 5, 2, false);

        mvc.perform(addItem(variant, 5).with(asCustomer(customer)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.lines[0].available").value(2))
            .andExpect(jsonPath("$.lines[0].sufficient").value(false))
            // Flagged, not removed and not repriced. Stock is enforced at
            // checkout; the cart only warns.
            .andExpect(jsonPath("$.lines[0].quantity").value(5))
            .andExpect(jsonPath("$.total").value("50.0000"));
    }

    /**
     * database-design.md: "A cart can legitimately hold a variant whose product
     * was archived or whose variant no longer exists; the caller needs to know
     * which lines to drop." Surfaced separately rather than as a null-filled
     * line, mirroring the proto's own missing_variant_ids.
     */
    @Test
    void aVariantUnknownToCatalogIsSurfacedAndExcludedFromTheTotal() throws Exception {
        catalogReturns(variant, "VND", true);
        mvc.perform(addItem(variant, 2).with(asCustomer(customer)));

        // The variant vanishes from catalog between the add and the read.
        given(catalog.getVariants(any())).willReturn(
            GetVariantsResponse.newBuilder().addMissingVariantIds(variant.toString()).build());

        mvc.perform(get(CART).with(asCustomer(customer)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.lines").isEmpty())
            .andExpect(jsonPath("$.unknownVariantIds[0]").value(variant.toString()))
            .andExpect(jsonPath("$.lineCount").value(0))
            .andExpect(jsonPath("$.total").value("0.0000"));
    }

    @Test
    void anArchivedProductIsShownAsNotPurchasableRatherThanHidden() throws Exception {
        catalogReturns(variant, "VND", true);
        mvc.perform(addItem(variant, 1).with(asCustomer(customer)));

        // Archived after it was added. add() refuses an unpurchasable variant,
        // but a cart already holding one must still render it.
        catalogReturns(variant, "VND", false);

        mvc.perform(get(CART).with(asCustomer(customer)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.lines[0].purchasable").value(false))
            .andExpect(jsonPath("$.lineCount").value(1));
    }

    // --- helpers ---

    private RequestPostProcessor asCustomer(UUID customerId) {
        return jwt().jwt(builder -> builder
            .subject(customerId.toString())
            .claim("typ", "access"));
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
    addItem(UUID variantId, int quantity) {
        return post(CART + "/items")
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"variantId\":\"" + variantId + "\",\"quantity\":" + quantity + "}");
    }

    private void catalogReturns(UUID variantId, String currency, boolean purchasable) {
        VariantDetail detail = VariantDetail.newBuilder()
            .setVariantId(variantId.toString())
            .setProductId(UUID.randomUUID().toString())
            .setProductSlug("test-product")
            .setSku("SKU-1")
            .setProductName("Test Product")
            .setVariantName("1kg")
            .setUnitCode("kg")
            .setPrice("10.00")
            .setCurrency(currency)
            .setPurchasable(purchasable)
            .setImageUrl("https://img.test/1.jpg")
            .setImageAlt("A test product")
            .build();

        given(catalog.getVariants(any()))
            .willReturn(GetVariantsResponse.newBuilder().addVariants(detail).build());
    }

    private void inventoryReports(UUID variantId, int requested, int available, boolean sufficient) {
        given(inventory.check(any())).willReturn(Map.of(
            variantId.toString(),
            LineAvailability.newBuilder()
                .setVariantId(variantId.toString())
                .setRequested(requested)
                .setAvailable(available)
                .setSufficient(sufficient)
                .build()));
    }
}
