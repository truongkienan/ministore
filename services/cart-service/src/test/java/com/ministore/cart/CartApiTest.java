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

import java.util.UUID;
import java.util.concurrent.TimeUnit;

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
     * Change Log v8.0: totals are quantity, not money. Price, name and image
     * arrive in TASK-085.
     */
    @Test
    void theResponseCarriesNoMoney() throws Exception {
        catalogReturns(variant, "VND", true);

        mvc.perform(addItem(variant, 3).with(asCustomer(customer)))
            .andExpect(jsonPath("$.lines[0].price").doesNotExist())
            .andExpect(jsonPath("$.total").doesNotExist())
            .andExpect(jsonPath("$.totalPrice").doesNotExist())
            .andExpect(jsonPath("$.totalQuantity").value(3));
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
            .setCurrency(currency)
            .setPurchasable(purchasable)
            .setPrice("10.00")
            .build();

        given(catalog.getVariants(any()))
            .willReturn(GetVariantsResponse.newBuilder().addVariants(detail).build());
    }
}
