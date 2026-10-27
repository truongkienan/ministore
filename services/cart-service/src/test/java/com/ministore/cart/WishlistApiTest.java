package com.ministore.cart;

import com.ministore.cart.client.ProductLookupClient;
import com.ministore.cart.client.StockCheckClient;
import com.ministore.catalog.grpc.GetVariantsResponse;
import com.ministore.catalog.grpc.VariantDetail;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Wishlists, TASK-087 — cart-service's first PostgreSQL behaviour.
 *
 * ProductLookupClient is mocked: its gRPC path is covered by ServiceTokenFlowTest
 * and catalog's own ProductLookupTest, so what matters here is how the wishlist
 * reacts to an answer.
 */
@AutoConfigureMockMvc
class WishlistApiTest extends AbstractIntegrationTest {

    private static final String WISHLIST = "/api/v1/wishlist";
    private static final String CART = "/api/v1/cart";

    @Autowired private MockMvc mvc;

    @MockitoBean private ProductLookupClient catalog;
    @MockitoBean private StockCheckClient inventory;

    private final UUID customer = UUID.randomUUID();
    private final UUID variant = UUID.randomUUID();

    /**
     * Unlike the cart, whose path is permitAll for guests. Here
     * anyRequest().authenticated() applies, so Spring's filter chain rejects
     * before the service is reached — a differently-shaped 401 from the cart's.
     */
    @Test
    void anUnauthenticatedCallIsRefusedBySpringNotByTheService() throws Exception {
        mvc.perform(get(WISHLIST))
            .andExpect(status().isUnauthorized());
    }

    /** A read must not create a row, or every visit to the page writes. */
    @Test
    void anEmptyWishlistHasANullIdAndCreatesNothing() throws Exception {
        mvc.perform(get(WISHLIST).with(asCustomer(customer)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.wishlistId").doesNotExist())
            .andExpect(jsonPath("$.name").value("My Wishlist"))
            .andExpect(jsonPath("$.lines").isEmpty())
            .andExpect(jsonPath("$.itemCount").value(0));

        assertThat(wishlistRows()).isZero();
    }

    @Test
    void savingAVariantCreatesTheWishlistAndEnrichesTheLine() throws Exception {
        catalogReturns(variant, "VND", true);

        mvc.perform(save(variant).with(asCustomer(customer)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.wishlistId").exists())
            .andExpect(jsonPath("$.itemCount").value(1))
            .andExpect(jsonPath("$.lines[0].variantId").value(variant.toString()))
            .andExpect(jsonPath("$.lines[0].productName").value("Test Product"))
            .andExpect(jsonPath("$.lines[0].unitPrice").value("10.00"))
            .andExpect(jsonPath("$.lines[0].imageUrl").value("https://img.test/1.jpg"))
            .andExpect(jsonPath("$.lines[0].savedAt").exists());

        assertThat(wishlistRows()).isEqualTo(1);
    }

    /**
     * The documented choice: a no-op, not a 409. A wishlist is a SET, so "save
     * this" asserted twice is the same assertion — deliberately unlike the
     * cart's add, which sums because two presses are two intentions.
     */
    @Test
    void savingTheSameVariantTwiceIsANoOpNotAConflict() throws Exception {
        catalogReturns(variant, "VND", true);

        mvc.perform(save(variant).with(asCustomer(customer)));
        mvc.perform(save(variant).with(asCustomer(customer)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.itemCount").value(1));

        assertThat(itemRows()).isEqualTo(1);
    }

    @Test
    void savingTwiceReusesTheSameWishlistRatherThanCreatingASecond() throws Exception {
        UUID second = UUID.randomUUID();
        catalogReturns(variant, "VND", true);
        mvc.perform(save(variant).with(asCustomer(customer)));

        // Both, because the response enriches every saved line — a stub naming
        // only the new variant would make the first one look unknown to catalog,
        // and itemCount counts rendered lines.
        catalogReturnsBoth(variant, second, "VND");
        mvc.perform(save(second).with(asCustomer(customer)))
            .andExpect(jsonPath("$.itemCount").value(2));

        // UNIQUE (customer_id, name) would refuse a second "My Wishlist" anyway;
        // this proves the service does not try.
        assertThat(wishlistRows()).isEqualTo(1);
    }

    @Test
    void anUnpurchasableVariantCannotBeSaved() throws Exception {
        catalogReturns(variant, "VND", false);

        mvc.perform(save(variant).with(asCustomer(customer)))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("VARIANT_NOT_PURCHASABLE"));
    }

    /**
     * Refused on the way in, but a line already saved stays visible if the
     * product is archived afterwards — a shopper should be told what they saved
     * is unavailable, not have it silently disappear.
     */
    @Test
    void aVariantArchivedAfterSavingIsStillShownAsNotPurchasable() throws Exception {
        catalogReturns(variant, "VND", true);
        mvc.perform(save(variant).with(asCustomer(customer)));

        catalogReturns(variant, "VND", false);

        mvc.perform(get(WISHLIST).with(asCustomer(customer)))
            .andExpect(jsonPath("$.lines[0].purchasable").value(false))
            .andExpect(jsonPath("$.itemCount").value(1));
    }

    @Test
    void aVariantDeletedFromCatalogIsSurfacedRatherThanDropped() throws Exception {
        catalogReturns(variant, "VND", true);
        mvc.perform(save(variant).with(asCustomer(customer)));

        given(catalog.getVariants(any())).willReturn(
            GetVariantsResponse.newBuilder().addMissingVariantIds(variant.toString()).build());

        mvc.perform(get(WISHLIST).with(asCustomer(customer)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.lines").isEmpty())
            .andExpect(jsonPath("$.unknownVariantIds[0]").value(variant.toString()));
    }

    @Test
    void removingALineReturnsTheRemainingWishlist() throws Exception {
        catalogReturns(variant, "VND", true);
        mvc.perform(save(variant).with(asCustomer(customer)));

        mvc.perform(delete(WISHLIST + "/items/" + variant).with(asCustomer(customer)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.lines").isEmpty())
            .andExpect(jsonPath("$.itemCount").value(0));

        assertThat(itemRows()).isZero();
    }

    @Test
    void removingSomethingNotSavedIsNotFound() throws Exception {
        catalogReturns(variant, "VND", true);
        mvc.perform(save(variant).with(asCustomer(customer)));

        mvc.perform(delete(WISHLIST + "/items/" + UUID.randomUUID()).with(asCustomer(customer)))
            .andExpect(status().isNotFound());
    }

    @Test
    void removingFromACustomerWithNoWishlistIsNotFound() throws Exception {
        mvc.perform(delete(WISHLIST + "/items/" + variant).with(asCustomer(customer)))
            .andExpect(status().isNotFound());
    }

    /** A bare POST moves one, which is the common case. */
    @Test
    void moveToCartWithNoBodyMovesOne() throws Exception {
        catalogReturns(variant, "VND", true);
        mvc.perform(save(variant).with(asCustomer(customer)));

        mvc.perform(post(WISHLIST + "/items/" + variant + "/move-to-cart")
                .with(asCustomer(customer)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.lines").isEmpty());

        // Gone from the wishlist, present in the cart.
        assertThat(itemRows()).isZero();
        mvc.perform(get(CART).with(asCustomer(customer)))
            .andExpect(jsonPath("$.lines[0].quantity").value(1));
    }

    @Test
    void moveToCartHonoursAnExplicitQuantity() throws Exception {
        catalogReturns(variant, "VND", true);
        mvc.perform(save(variant).with(asCustomer(customer)));

        mvc.perform(post(WISHLIST + "/items/" + variant + "/move-to-cart")
                .with(asCustomer(customer))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"quantity\":3}"))
            .andExpect(status().isOk());

        mvc.perform(get(CART).with(asCustomer(customer)))
            .andExpect(jsonPath("$.lines[0].quantity").value(3));
    }

    @Test
    void movingSomethingNotSavedIsNotFoundAndTouchesNoCart() throws Exception {
        mvc.perform(post(WISHLIST + "/items/" + variant + "/move-to-cart")
                .with(asCustomer(customer)))
            .andExpect(status().isNotFound());

        mvc.perform(get(CART).with(asCustomer(customer)))
            .andExpect(jsonPath("$.lines").isEmpty());
    }

    /**
     * Ownership by construction. No wishlist id appears in any path, so the API
     * offers no way to name another customer's.
     */
    @Test
    void twoCustomersWishlistsAreIndependent() throws Exception {
        UUID other = UUID.randomUUID();
        catalogReturns(variant, "VND", true);

        mvc.perform(save(variant).with(asCustomer(customer)));

        mvc.perform(get(WISHLIST).with(asCustomer(other)))
            .andExpect(jsonPath("$.lines").isEmpty());

        mvc.perform(get(WISHLIST).with(asCustomer(customer)))
            .andExpect(jsonPath("$.itemCount").value(1));

        assertThat(wishlistRows()).isEqualTo(1);
    }

    // --- helpers ---

    private RequestPostProcessor asCustomer(UUID customerId) {
        return jwt().jwt(builder -> builder
            .subject(customerId.toString())
            .claim("typ", "access"));
    }

    private MockHttpServletRequestBuilder save(UUID variantId) {
        return post(WISHLIST + "/items")
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"variantId\":\"" + variantId + "\"}");
    }

    private void catalogReturns(UUID variantId, String currency, boolean purchasable) {
        given(catalog.getVariants(any())).willReturn(GetVariantsResponse.newBuilder()
            .addVariants(detail(variantId, currency, purchasable))
            .build());
        given(inventory.check(any())).willReturn(Map.of());
    }

    /**
     * For a wishlist holding two variants, both of which need enriching.
     *
     * A stub naming only the newest variant makes every earlier one look unknown
     * to catalog, and the symptom is always a count one short — the same trap
     * CartApiTest hit in aSecondCurrencyIsRefused. Any test that saves two
     * things needs the stub to describe both.
     */
    private void catalogReturnsBoth(UUID first, UUID second, String currency) {
        given(catalog.getVariants(any())).willReturn(GetVariantsResponse.newBuilder()
            .addVariants(detail(first, currency, true))
            .addVariants(detail(second, currency, true))
            .build());
        given(inventory.check(any())).willReturn(Map.of());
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

    private int wishlistRows() {
        return jdbc.queryForObject("SELECT count(*) FROM wishlists", Integer.class);
    }

    private int itemRows() {
        return jdbc.queryForObject("SELECT count(*) FROM wishlist_items", Integer.class);
    }
}
