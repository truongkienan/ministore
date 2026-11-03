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
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.BDDMockito.given;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Total calculation — TASK-100.
 *
 * TASK-100 asks for "unit tests for the state machine and total calculation".
 * The state machine has them; this closes the other half, and the word "unit"
 * is deliberately not honoured literally. The arithmetic lives inside
 * CheckoutValidationService.quote, which needs four stubbed upstreams, so a
 * true unit test would require extracting a three-line calculation into its own
 * class. That is a change to shipped code in a task that asked only for tests,
 * and the properties worth pinning are all observable through the real path.
 * Recorded rather than quietly substituted.
 *
 * WHY THIS EXISTS AT ALL, given CheckoutApiTest already asserts amounts: that
 * suite stubs a cart with ONE line. A sum over one element cannot distinguish
 * `sum` from `first`, so `subtotal = Σ lineTotal` was never actually exercised.
 * Every test here uses two or more lines.
 *
 * AND BECAUSE SCALE IS THIS PROJECT'S RECURRING TRAP. TASK-091 shipped a defect
 * where catalog's REST API reported 125.5 and its proto 125.5000, and
 * BigDecimal.equals being scale-sensitive would have refused every checkout as
 * stale. orders.total_amount is NUMERIC(19,4); nothing pinned that the computed
 * values keep that scale through multiplication and summation until now.
 */
@AutoConfigureMockMvc
@TestPropertySource(properties = {
    "spring.kafka.bootstrap-servers=localhost:1",
    "ministore.outbox.relay.enabled=false"
})
class CheckoutTotalsTest extends AbstractIntegrationTest {

    private static final String PREVIEW = "/api/v1/checkout/preview";
    private static final String ORDERS = "/api/v1/orders";

    @Autowired private MockMvc mvc;

    @MockitoBean private CartClient carts;
    @MockitoBean private CustomerClient customers;
    @MockitoBean private ProductLookupClient catalog;
    @MockitoBean private StockCheckClient inventory;

    private final UUID customerId = UUID.randomUUID();
    private final UUID addressId = UUID.randomUUID();

    // ===================================================================
    //  The sum — which one cart line could never have tested
    // ===================================================================

    /**
     * THREE lines, three different prices, three different quantities. The
     * subtotal is the sum of the line totals and nothing else.
     *
     * 10.0000x1 + 20.5000x3 + 7.2500x2 = 10.0000 + 61.5000 + 14.5000 = 86.0000
     */
    @Test
    void theSubtotalIsTheSumOfEveryLineTotal() throws Exception {
        var lines = new LinkedHashMap<String, Integer>();
        lines.put("10.0000", 1);
        lines.put("20.5000", 3);
        lines.put("7.2500", 2);

        stub(lines);

        mvc.perform(preview(lines))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.lines.length()").value(3))
            .andExpect(jsonPath("$.lines[0].lineTotal").value("10.0000"))
            .andExpect(jsonPath("$.lines[1].lineTotal").value("61.5000"))
            .andExpect(jsonPath("$.lines[2].lineTotal").value("14.5000"))
            .andExpect(jsonPath("$.subtotalAmount").value("86.0000"))
            .andExpect(jsonPath("$.totalAmount").value("86.0000"));
    }

    /** lineTotal is unitPrice x quantity, not unitPrice. */
    @Test
    void eachLineTotalIsThePriceTimesTheQuantity() throws Exception {
        var lines = new LinkedHashMap<String, Integer>();
        lines.put("3.3300", 7);
        lines.put("100.0000", 11);

        stub(lines);

        mvc.perform(preview(lines))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.lines[0].lineTotal").value("23.3100"))
            .andExpect(jsonPath("$.lines[1].lineTotal").value("1100.0000"))
            .andExpect(jsonPath("$.subtotalAmount").value("1123.3100"));
    }

    // ===================================================================
    //  Scale
    // ===================================================================

    /**
     * SCALE 4 SURVIVES BOTH OPERATIONS, which is the property that matters most
     * here and the one no existing test pinned.
     *
     * orders.total_amount is NUMERIC(19,4). BigDecimal.multiply ADDS the scales
     * of its operands, so a scale-4 price times a scale-0 quantity gives scale 4
     * — and `add` takes the larger scale, so summing scale-4 values stays scale
     * 4. Both hold today; neither is guaranteed by anything but the code's
     * current shape. A `divide` introduced for a discount later would be the
     * first thing to break it, and it would surface as a stored value with the
     * wrong number of decimals rather than as an error.
     */
    @Test
    void everyAmountKeepsFourDecimalPlaces() throws Exception {
        var lines = new LinkedHashMap<String, Integer>();
        lines.put("1.0000", 1);
        lines.put("2.5000", 2);

        stub(lines);

        mvc.perform(preview(lines))
            .andExpect(status().isOk())
            // Asserted as STRINGS, deliberately. A numeric comparison would pass
            // for "6.0" and "6" too, which is exactly the distinction at issue.
            .andExpect(jsonPath("$.lines[0].lineTotal").value("1.0000"))
            .andExpect(jsonPath("$.lines[1].lineTotal").value("5.0000"))
            .andExpect(jsonPath("$.subtotalAmount").value("6.0000"))
            .andExpect(jsonPath("$.shippingAmount").value("0.0000"))
            .andExpect(jsonPath("$.discountAmount").value("0.0000"))
            .andExpect(jsonPath("$.totalAmount").value("6.0000"));
    }

    /**
     * A price arriving with FEWER decimals than the column keeps is normalised
     * to four, not echoed.
     *
     * The mechanism is CheckoutValidationService.authoritativePrice, which ends
     * `return price.setScale(MONEY_SCALE)`. Without it, "5.5" times 2 would be
     * 11.0 at scale 1 and the subtotal would serialise as "21.0" — which is the
     * TASK-091 defect's exact shape, catalog's REST API having reported 125.5
     * while its proto reported 125.5000.
     */
    @Test
    void aPriceWithFewerDecimalsIsNormalisedToFour() throws Exception {
        var lines = new LinkedHashMap<String, Integer>();
        lines.put("5.5", 2);
        lines.put("10", 1);

        stub(lines);

        mvc.perform(preview(lines))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.lines[0].unitPrice").value("5.5000"))
            .andExpect(jsonPath("$.lines[1].unitPrice").value("10.0000"))
            .andExpect(jsonPath("$.subtotalAmount").value("21.0000"))
            .andExpect(jsonPath("$.totalAmount").value("21.0000"));
    }

    /**
     * A price with MORE precision than the money columns hold is REFUSED, not
     * rounded — and refusing is the right direction.
     *
     * authoritativePrice checks `price.scale() > MONEY_SCALE` and throws; the
     * subtotal and line totals then use RoundingMode.UNNECESSARY, which throws
     * rather than rounding if it ever has to. Silently rounding would mean
     * charging a customer an amount nobody computed, and the difference would be
     * fractions of a dong per line and therefore invisible.
     *
     * A 500 is the correct answer to catalog sending something this service
     * cannot represent: it is not the customer's error to fix, and there is no
     * safe amount to charge instead.
     */
    @Test
    void aPriceTooPreciseForTheMoneyColumnsIsRefusedRatherThanRounded() throws Exception {
        var lines = new LinkedHashMap<String, Integer>();
        lines.put("1.000005", 1);

        stub(lines);

        mvc.perform(preview(lines))
            .andExpect(status().isInternalServerError());
    }

    /**
     * A realistic VND order, where the numbers are large. NUMERIC(19,4) holds up
     * to fifteen integral digits, and a sum of six-figure prices must not lose
     * precision on the way.
     *
     * 1_250_000.0000 x 3 + 899_999.5000 x 2 = 3_750_000.0000 + 1_799_999.0000
     */
    @Test
    void largeVndAmountsKeepFullPrecision() throws Exception {
        var lines = new LinkedHashMap<String, Integer>();
        lines.put("1250000.0000", 3);
        lines.put("899999.5000", 2);

        stub(lines);

        mvc.perform(preview(lines))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.subtotalAmount").value("5549999.0000"))
            .andExpect(jsonPath("$.totalAmount").value("5549999.0000"));
    }

    // ===================================================================
    //  The formula, and the constraint that duplicates it
    // ===================================================================

    /**
     * total = subtotal + shipping − discount, with both addends zero while
     * shipping-service and promotion-service are deferred.
     *
     * CheckoutApiTest asserts the two are zero; this asserts the RELATIONSHIP,
     * so that giving either a real value cannot silently stop reaching the
     * total. CheckoutQuote's comment promises the formula is "written out rather
     * than collapsed to `subtotal`" for exactly this reason.
     */
    @Test
    void theTotalIsSubtotalPlusShippingMinusDiscount() throws Exception {
        var lines = new LinkedHashMap<String, Integer>();
        lines.put("12.3400", 5);
        lines.put("0.6600", 1);

        stub(lines);

        String body = mvc.perform(preview(lines))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();

        BigDecimal subtotal = amount(body, "subtotalAmount");
        BigDecimal shipping = amount(body, "shippingAmount");
        BigDecimal discount = amount(body, "discountAmount");
        BigDecimal total = amount(body, "totalAmount");

        // compareTo, not equals: BigDecimal.equals is scale-sensitive, which is
        // the TASK-091 defect. Scale is asserted separately above.
        assertThat(total).usingComparator(BigDecimal::compareTo)
            .isEqualTo(subtotal.add(shipping).subtract(discount));
    }

    /**
     * THE RULE LIVES IN TWO PLACES AND THEY MUST AGREE.
     *
     * CheckoutValidationService computes total = subtotal + shipping − discount
     * in Java; ck_orders_total enforces the same equation in PostgreSQL. A
     * created order proves they agree, because a disagreement is a constraint
     * violation at insert rather than a wrong number — and this is the only test
     * in the suite that exercises both expressions of the rule against the same
     * figures.
     *
     * Also checks the stored subtotal against the summed line totals, which
     * database-design.md notes a CHECK cannot do: "orders.subtotal_amount to
     * SUM(order_items.line_total), because a CHECK cannot" reference other rows.
     */
    @Test
    void theStoredRowSatisfiesTheDatabasesOwnTotalConstraint() throws Exception {
        var lines = new LinkedHashMap<String, Integer>();
        lines.put("19.9900", 3);
        lines.put("5.0100", 2);

        stub(lines);

        mvc.perform(post(ORDERS)
                .with(jwt().jwt(j -> j.subject(customerId.toString())))
                .contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", "totals-" + UUID.randomUUID())
                .content(checkoutBody(lines)))
            .andExpect(status().isCreated());

        Map<String, Object> row = jdbc.queryForMap("""
            SELECT subtotal_amount, shipping_amount, discount_amount, total_amount
            FROM orders
            """);

        BigDecimal subtotal = (BigDecimal) row.get("subtotal_amount");
        BigDecimal shipping = (BigDecimal) row.get("shipping_amount");
        BigDecimal discount = (BigDecimal) row.get("discount_amount");
        BigDecimal total = (BigDecimal) row.get("total_amount");

        assertThat(total).usingComparator(BigDecimal::compareTo)
            .isEqualTo(subtotal.add(shipping).subtract(discount));

        // 19.99x3 + 5.01x2 = 59.97 + 10.02 = 69.99
        assertThat(total).usingComparator(BigDecimal::compareTo)
            .isEqualTo(new BigDecimal("69.99"));

        // And the subtotal equals the sum of the lines it was built from —
        // a relationship no CHECK constraint can express.
        BigDecimal summedLines = jdbc.queryForObject(
            "SELECT sum(line_total) FROM order_items", BigDecimal.class);
        assertThat(subtotal).usingComparator(BigDecimal::compareTo).isEqualTo(summedLines);
    }

    /**
     * The order's amounts match the preview's for the same cart. A customer
     * agreed to the preview's number, and creation recomputes from catalog
     * rather than trusting the request — so the two must land on the same
     * figure.
     */
    @Test
    void theCreatedOrderTotalMatchesThePreviewTotal() throws Exception {
        var lines = new LinkedHashMap<String, Integer>();
        lines.put("33.3300", 3);
        lines.put("0.0100", 1);

        stub(lines);

        String preview = mvc.perform(preview(lines))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();

        mvc.perform(post(ORDERS)
                .with(jwt().jwt(j -> j.subject(customerId.toString())))
                .contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", "totals-" + UUID.randomUUID())
                .content(checkoutBody(lines)))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.totalAmount").value(
                amount(preview, "totalAmount").toPlainString()));
    }

    // ===================================================================
    //  Fixtures
    // ===================================================================

    /**
     * Stubs a cart of N lines, one variant per entry, and the catalog and
     * inventory answers that match it. Insertion order is preserved so the
     * assertions above can index into $.lines.
     */
    private final List<UUID> variantIds = new ArrayList<>();

    private void stub(Map<String, Integer> priceToQuantity) {
        variantIds.clear();
        List<CartLine> cart = new ArrayList<>();
        GetVariantsResponse.Builder variants = GetVariantsResponse.newBuilder();
        Map<String, StockCheckClient.LineStock> stock = new HashMap<>();

        int i = 0;
        for (Map.Entry<String, Integer> entry : priceToQuantity.entrySet()) {
            UUID variantId = UUID.randomUUID();
            variantIds.add(variantId);

            cart.add(new CartLine(variantId, entry.getValue()));
            variants.addVariants(variant(variantId, entry.getKey(), ++i));
            // Generous, so stock never becomes the reason a test fails.
            stock.put(variantId.toString(), new StockCheckClient.LineStock(1000, true));
        }

        given(carts.currentCart()).willReturn(new CartSnapshot(cart, List.of(), "VND"));
        given(customers.myProfile()).willReturn(
            new CustomerProfile(customerId, "totals@example.invalid", "Totals Probe"));
        given(customers.myAddresses()).willReturn(List.of(address(addressId)));
        given(catalog.getVariants(anyCollection())).willReturn(variants.build());
        given(inventory.checkAvailability(any())).willReturn(stock);
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
        preview(Map<String, Integer> lines) {
        return post(PREVIEW)
            .with(jwt().jwt(j -> j.subject(customerId.toString())))
            .contentType(MediaType.APPLICATION_JSON)
            .content(checkoutBody(lines));
    }

    /**
     * expectedPrices must carry the price the client was shown, one per cart
     * line — TASK-091 refuses a checkout whose expectations are stale. Here they
     * always match catalog, because staleness is CheckoutApiTest's subject and
     * not this one's.
     */
    private String checkoutBody(Map<String, Integer> lines) {
        String expected = variantIds.stream()
            .map(id -> {
                int index = variantIds.indexOf(id);
                String price = new ArrayList<>(lines.keySet()).get(index);
                return "{\"variantId\":\"%s\",\"unitPrice\":\"%s\"}".formatted(id, price);
            })
            .collect(Collectors.joining(","));

        return """
            {"addressId":"%s","paymentMethod":"COD","expectedPrices":[%s]}
            """.formatted(addressId, expected);
    }

    private static BigDecimal amount(String json, String field) {
        String marker = "\"" + field + "\":\"";
        int from = json.indexOf(marker) + marker.length();
        return new BigDecimal(json.substring(from, json.indexOf('"', from)));
    }

    private static VariantDetail variant(UUID variantId, String price, int index) {
        return VariantDetail.newBuilder()
            .setVariantId(variantId.toString())
            .setProductId(UUID.randomUUID().toString())
            .setSku("TOTALS-SKU-" + index)
            .setProductName("Totals Product " + index)
            .setVariantName("500g pack")
            .setUnitCode("PACK")
            .setPrice(price)
            .setCurrency("VND")
            .setPurchasable(true)
            .build();
    }

    private static CustomerAddress address(UUID id) {
        return new CustomerAddress(id, "Totals Probe", "0900000000", "1 Probe Street",
            900101, "DEV Ward Alpha (Ha Noi)", "Ha Noi", "Vietnam");
    }
}
