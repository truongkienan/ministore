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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;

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

    /**
     * Inverts the TASK-084 test of the same shape, which asserted 401 with the
     * note "guest carts arrive in TASK-086". This is TASK-086.
     *
     * A read mints nothing: a guest with no token gets an empty cart and NO
     * X-Cart-Token, because minting on a GET would hand one to every crawler,
     * each creating a Redis key that then sits for its full 30-day TTL.
     */
    @Test
    void aReadWithNoTokenAndNoCustomerIsAnEmptyCartAndMintsNothing() throws Exception {
        mvc.perform(get(CART))
            .andExpect(status().isOk())
            .andExpect(header().doesNotExist("X-Cart-Token"))
            .andExpect(jsonPath("$.lines").isEmpty())
            .andExpect(jsonPath("$.lineCount").value(0));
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

    /** A write has to land somewhere, and the shopper has demonstrably acted. */
    @Test
    void aGuestWriteMintsATokenAndReturnsItOnceOnly() throws Exception {
        catalogReturns(variant, "VND", true);

        String token = mvc.perform(addItem(variant, 2))
            .andExpect(status().isOk())
            .andExpect(header().exists("X-Cart-Token"))
            .andExpect(jsonPath("$.lines[0].quantity").value(2))
            .andReturn().getResponse().getHeader("X-Cart-Token");

        assertThat(token).isNotNull().hasSize(43);

        // Echoing it on every response would be noise the client must learn to
        // ignore, and would leak the token into logs far more often than needed.
        mvc.perform(addItem(variant, 1).header("X-Cart-Token", token))
            .andExpect(header().doesNotExist("X-Cart-Token"))
            .andExpect(jsonPath("$.lines[0].quantity").value(3));
    }

    @Test
    void aGuestCartGetsTheThirtyDayTtlNotTheCustomerNinety() throws Exception {
        catalogReturns(variant, "VND", true);

        String token = mvc.perform(addItem(variant, 1))
            .andReturn().getResponse().getHeader("X-Cart-Token");

        // The bug this task fixed: touch() hardcoded customerTtl, so a guest
        // cart would have silently received 90 days while guestTtl sat unused.
        Long ttl = redis.getExpire("cart:guest:" + token, TimeUnit.SECONDS);
        assertThat(ttl)
            .isGreaterThan(java.time.Duration.ofDays(29).toSeconds())
            .isLessThanOrEqualTo(java.time.Duration.ofDays(30).toSeconds());
    }

    @Test
    void anAuthenticatedCallerIgnoresAPresentedGuestToken() throws Exception {
        catalogReturns(variant, "VND", true);

        String token = mvc.perform(addItem(variant, 5))
            .andReturn().getResponse().getHeader("X-Cart-Token");

        // Merging implicitly here would make a GET have side effects; the merge
        // has its own endpoint. The customer's own cart is empty.
        mvc.perform(get(CART).with(asCustomer(customer)).header("X-Cart-Token", token))
            .andExpect(jsonPath("$.lines").isEmpty());

        // And the guest cart is untouched.
        mvc.perform(get(CART).header("X-Cart-Token", token))
            .andExpect(jsonPath("$.lines[0].quantity").value(5));
    }

    /**
     * MAX, not sum. database-design.md: "a guest who adds 2kg and whose saved
     * cart already holds 2kg wants 2kg, not 4kg." Deliberately different from
     * the add path, which sums, because two presses ARE two intentions.
     */
    @Test
    void mergeTakesTheHigherQuantityAndRemovesTheGuestCart() throws Exception {
        catalogReturns(variant, "VND", true);

        // Saved cart: 2. Guest cart: 5.
        mvc.perform(addItem(variant, 2).with(asCustomer(customer)));
        String token = mvc.perform(addItem(variant, 5))
            .andReturn().getResponse().getHeader("X-Cart-Token");

        mvc.perform(merge(token).with(asCustomer(customer)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.lines[0].quantity").value(5));

        assertThat(redis.hasKey("cart:guest:" + token)).isFalse();
    }

    @Test
    void mergeBringsAcrossVariantsTheCustomerCartDidNotHave() throws Exception {
        UUID second = UUID.randomUUID();
        catalogReturns(variant, "VND", true);
        mvc.perform(addItem(variant, 1).with(asCustomer(customer)));

        catalogReturns(second, "VND", true);
        String token = mvc.perform(addItem(second, 4))
            .andReturn().getResponse().getHeader("X-Cart-Token");

        catalogReturnsBoth(variant, second, "VND");

        mvc.perform(merge(token).with(asCustomer(customer)))
            .andExpect(jsonPath("$.lineCount").value(2))
            .andExpect(jsonPath("$.totalQuantity").value(5));
    }

    /** Idempotent by construction: the guest key is deleted last. */
    @Test
    void mergingTwiceIsANoOpTheSecondTime() throws Exception {
        catalogReturns(variant, "VND", true);
        String token = mvc.perform(addItem(variant, 3))
            .andReturn().getResponse().getHeader("X-Cart-Token");

        mvc.perform(merge(token).with(asCustomer(customer)))
            .andExpect(jsonPath("$.lines[0].quantity").value(3));

        mvc.perform(merge(token).with(asCustomer(customer)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.lines[0].quantity").value(3));
    }

    /**
     * Refused, not reconciled. "A cart holds exactly one currency" is an
     * invariant, and TASK-084 already refuses a second at write time — merging
     * into a mixed cart would break the rule by the back door. Nothing is
     * written and the guest cart survives, so the client can offer a choice.
     */
    @Test
    void mergeIsRefusedWhenTheTwoCartsDisagreeOnCurrency() throws Exception {
        catalogReturns(variant, "VND", true);
        mvc.perform(addItem(variant, 1).with(asCustomer(customer)));

        UUID dollarVariant = UUID.randomUUID();
        catalogReturns(dollarVariant, "USD", true);
        String token = mvc.perform(addItem(dollarVariant, 1))
            .andReturn().getResponse().getHeader("X-Cart-Token");

        mvc.perform(merge(token).with(asCustomer(customer)))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("CURRENCY_MISMATCH"));

        // Nothing changed and nothing was lost.
        assertThat(redis.hasKey("cart:guest:" + token)).isTrue();
        catalogReturns(variant, "VND", true);
        mvc.perform(get(CART).with(asCustomer(customer)))
            .andExpect(jsonPath("$.currency").value("VND"))
            .andExpect(jsonPath("$.lineCount").value(1));
    }

    @Test
    void mergeRequiresAnAuthenticatedCustomer() throws Exception {
        mvc.perform(merge("x".repeat(43)))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("AUTHENTICATION_REQUIRED"));
    }

    @Test
    void aMalformedGuestTokenIsRejectedBeforeItReachesRedis() throws Exception {
        mvc.perform(merge("short").with(asCustomer(customer)))
            .andExpect(status().isBadRequest());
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
        given(catalog.getVariants(any())).willReturn(GetVariantsResponse.newBuilder()
            .addVariants(detail(variantId, currency, purchasable))
            .build());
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

    private MockHttpServletRequestBuilder merge(String guestToken) {
        return post(CART + "/merge")
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"guestToken\":\"" + guestToken + "\"}");
    }

    /** For a merge that produces two lines, both of which then need enriching. */
    private void catalogReturnsBoth(UUID first, UUID second, String currency) {
        given(catalog.getVariants(any())).willReturn(GetVariantsResponse.newBuilder()
            .addVariants(detail(first, currency, true))
            .addVariants(detail(second, currency, true))
            .build());
    }

    private VariantDetail detail(UUID variantId, String currency, boolean purchasable) {
        return VariantDetail.newBuilder()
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
    }
}
