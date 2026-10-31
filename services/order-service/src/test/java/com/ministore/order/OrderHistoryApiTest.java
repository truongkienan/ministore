package com.ministore.order;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * A customer's own order history, TASK-094.
 *
 * The expected result is "a customer sees only their own orders; another
 * customer's order id returns 403 or 404 per the documented choice". The
 * documented choice is 403 — customer-service's CustomerProfileTest pins that a
 * foreign id "is still forbidden, not not-found" — and the tests below assert
 * that a NON-EXISTENT id gets the same 403, because distinguishing the two would
 * make the endpoint an oracle for which order ids exist.
 *
 * Orders are inserted directly: these are read endpoints, and creating fixtures
 * through the checkout path would mean stubbing five upstreams to test a SELECT.
 * placedAt is set explicitly so the newest-first ordering is asserted against
 * known values rather than insertion order.
 */
@AutoConfigureMockMvc
@TestPropertySource(properties = {
    "spring.kafka.bootstrap-servers=localhost:1",
    "ministore.outbox.relay.enabled=false"
})
class OrderHistoryApiTest extends AbstractIntegrationTest {

    private static final String ORDERS = "/api/v1/orders";

    @Autowired private MockMvc mvc;

    private final UUID mine = UUID.randomUUID();
    private final UUID someoneElse = UUID.randomUUID();

    // ------------------------------------------------------------------ listing

    @Test
    void aCustomerSeesOnlyTheirOwnOrders() throws Exception {
        insertOrder(mine, "PENDING", daysAgo(1));
        insertOrder(mine, "PAID", daysAgo(2));
        insertOrder(someoneElse, "PENDING", daysAgo(1));

        mvc.perform(get(ORDERS).with(asCustomer(mine)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.content.length()").value(2))
            .andExpect(jsonPath("$.totalElements").value(2));
    }

    /**
     * Newest first, which is what idx_orders_customer_placed exists for. The
     * sort lives in the repository method name so no caller can substitute one —
     * sorting by created_at or id would silently stop using that index.
     */
    @Test
    void ordersComeBackNewestFirst() throws Exception {
        insertOrder(mine, "PENDING", daysAgo(5), "MS-OLD");
        insertOrder(mine, "PENDING", daysAgo(1), "MS-NEW");
        insertOrder(mine, "PENDING", daysAgo(3), "MS-MID");

        mvc.perform(get(ORDERS).with(asCustomer(mine)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.content[0].orderNumber").value("MS-NEW"))
            .andExpect(jsonPath("$.content[1].orderNumber").value("MS-MID"))
            .andExpect(jsonPath("$.content[2].orderNumber").value("MS-OLD"));
    }

    @Test
    void anEmptyHistoryIsAnEmptyPageNotAnError() throws Exception {
        mvc.perform(get(ORDERS).with(asCustomer(mine)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.content.length()").value(0))
            .andExpect(jsonPath("$.totalElements").value(0))
            .andExpect(jsonPath("$.first").value(true))
            .andExpect(jsonPath("$.last").value(true));
    }

    @Test
    void theStatusFilterNarrowsTheList() throws Exception {
        insertOrder(mine, "PENDING", daysAgo(1));
        insertOrder(mine, "PAID", daysAgo(2));
        insertOrder(mine, "PAID", daysAgo(3));

        mvc.perform(get(ORDERS).param("status", "PAID").with(asCustomer(mine)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.content.length()").value(2))
            .andExpect(jsonPath("$.totalElements").value(2));
    }

    /**
     * A filter that matches nothing is an empty page, not a 404. The customer
     * has no REFUNDED orders; that is an answer, not a missing resource.
     */
    @Test
    void aFilterMatchingNothingIsAnEmptyPage() throws Exception {
        insertOrder(mine, "PENDING", daysAgo(1));

        mvc.perform(get(ORDERS).param("status", "REFUNDED").with(asCustomer(mine)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.content.length()").value(0));
    }

    /** An unparseable status is a 400, not a silently ignored filter. */
    @Test
    void anUnknownStatusIsRejected() throws Exception {
        mvc.perform(get(ORDERS).param("status", "NOT_A_STATUS").with(asCustomer(mine)))
            .andExpect(status().isBadRequest());
    }

    // --------------------------------------------------------------- pagination

    @Test
    void theSecondPageCarriesTheRemainderAndTheEnvelopeIsConsistent() throws Exception {
        for (int i = 0; i < 5; i++) {
            insertOrder(mine, "PENDING", daysAgo(i + 1));
        }

        mvc.perform(get(ORDERS).param("page", "0").param("size", "2").with(asCustomer(mine)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.content.length()").value(2))
            .andExpect(jsonPath("$.page").value(0))
            .andExpect(jsonPath("$.size").value(2))
            .andExpect(jsonPath("$.totalElements").value(5))
            .andExpect(jsonPath("$.totalPages").value(3))
            .andExpect(jsonPath("$.first").value(true))
            .andExpect(jsonPath("$.last").value(false));

        mvc.perform(get(ORDERS).param("page", "2").param("size", "2").with(asCustomer(mine)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.content.length()").value(1))
            .andExpect(jsonPath("$.first").value(false))
            .andExpect(jsonPath("$.last").value(true));
    }

    /**
     * A crafted size cannot pull the whole table. 100 is the clamp; asking for
     * 100000 gets 100, not an error, because the request is answerable.
     */
    @Test
    void anAbsurdPageSizeIsClampedRatherThanHonoured() throws Exception {
        insertOrder(mine, "PENDING", daysAgo(1));

        mvc.perform(get(ORDERS).param("size", "100000").with(asCustomer(mine)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.size").value(100));
    }

    /** size=0 is a client bug; returning nothing would look like an empty history. */
    @Test
    void aZeroPageSizeFallsBackToTheDefault() throws Exception {
        insertOrder(mine, "PENDING", daysAgo(1));

        mvc.perform(get(ORDERS).param("size", "0").with(asCustomer(mine)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.size").value(20))
            .andExpect(jsonPath("$.content.length()").value(1));
    }

    @Test
    void aNegativePageIsTreatedAsTheFirst() throws Exception {
        insertOrder(mine, "PENDING", daysAgo(1));

        mvc.perform(get(ORDERS).param("page", "-3").with(asCustomer(mine)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.page").value(0));
    }

    // -------------------------------------------------------------------- detail

    /**
     * The lines come back, which is the JOIN FETCH working. Without it this is a
     * LazyInitializationException after the transaction closes — exactly the
     * defect TASK-092's duplicate-recovery path hit, and the reason this query
     * fetches rather than relies on open-in-view.
     */
    @Test
    void detailReturnsTheOrderWithItsLines() throws Exception {
        UUID orderId = insertOrder(mine, "PAID", daysAgo(1), "MS-DETAIL");
        insertItem(orderId, "SKU-1", 2, "50.0000", "100.0000");
        insertItem(orderId, "SKU-2", 1, "25.0000", "25.0000");

        mvc.perform(get(ORDERS + "/" + orderId).with(asCustomer(mine)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.orderNumber").value("MS-DETAIL"))
            .andExpect(jsonPath("$.status").value("PAID"))
            .andExpect(jsonPath("$.lines.length()").value(2))
            .andExpect(jsonPath("$.shippingAddress.recipientName").value("Probe Recipient"));
    }

    @Test
    void anotherCustomersOrderIsForbidden() throws Exception {
        UUID theirs = insertOrder(someoneElse, "PAID", daysAgo(1));

        mvc.perform(get(ORDERS + "/" + theirs).with(asCustomer(mine)))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("ORDER_NOT_OWNED"));
    }

    /**
     * The same 403, and that is the point rather than an oversight. A 404 here
     * and a 403 above would tell a caller which order ids exist — the property
     * customer-service had to engineer deliberately and this gets for free,
     * because the query is scoped by customer and cannot distinguish the cases.
     */
    @Test
    void anOrderThatExistsNowhereIsAlsoForbiddenNotNotFound() throws Exception {
        mvc.perform(get(ORDERS + "/" + UUID.randomUUID()).with(asCustomer(mine)))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("ORDER_NOT_OWNED"));
    }

    @Test
    void aMalformedOrderIdIsABadRequest() throws Exception {
        mvc.perform(get(ORDERS + "/not-a-uuid").with(asCustomer(mine)))
            .andExpect(status().isBadRequest());
    }

    // ------------------------------------------------------------ authentication

    @Test
    void listingWithoutATokenIsUnauthorised() throws Exception {
        mvc.perform(get(ORDERS)).andExpect(status().isUnauthorized());
    }

    @Test
    void detailWithoutATokenIsUnauthorised() throws Exception {
        mvc.perform(get(ORDERS + "/" + UUID.randomUUID())).andExpect(status().isUnauthorized());
    }

    // ------------------------------------------------------------- the fixtures

    private static org.springframework.test.web.servlet.request.RequestPostProcessor
        asCustomer(UUID customerId) {
        return jwt().jwt(j -> j.subject(customerId.toString()));
    }

    private static Instant daysAgo(int days) {
        return Instant.now().minus(days, ChronoUnit.DAYS);
    }

    private UUID insertOrder(UUID customerId, String status, Instant placedAt) {
        return insertOrder(customerId, status, placedAt, null);
    }

    /**
     * Every NOT NULL column supplied, and the amounts satisfy ck_orders_total,
     * so a change to that constraint breaks this loudly rather than skewing the
     * suite.
     */
    private UUID insertOrder(UUID customerId, String status, Instant placedAt, String orderNumber) {
        UUID id = UUID.randomUUID();
        String suffix = id.toString().substring(0, 8);

        jdbc.update("""
            INSERT INTO orders (
                id, order_number, idempotency_key, customer_id,
                customer_email, customer_name, status, payment_method, currency,
                subtotal_amount, shipping_amount, discount_amount, total_amount,
                shipping_recipient_name, shipping_phone, shipping_line1,
                shipping_ward_name, shipping_province_name, shipping_country_name,
                placed_at)
            VALUES (?, ?, ?, ?, 'probe@example.invalid', 'Probe Customer', ?, 'COD', 'VND',
                    125.0000, 0.0000, 0.0000, 125.0000,
                    'Probe Recipient', '0900000000', '1 Probe Street',
                    'Probe Ward', 'Probe Province', 'Vietnam', ?)
            """,
            id,
            orderNumber == null ? "MS-H-" + suffix : orderNumber,
            "key-" + suffix,
            customerId,
            status,
            java.sql.Timestamp.from(placedAt));

        return id;
    }

    private void insertItem(UUID orderId, String sku, int quantity,
                            String unitPrice, String lineTotal) {
        jdbc.update("""
            INSERT INTO order_items (
                id, order_id, variant_id, product_id, sku, product_name,
                variant_name, unit_code, unit_price, quantity, line_total)
            VALUES (?, ?, ?, ?, ?, 'Probe Product', '500g', 'kg', ?, ?, ?)
            """,
            UUID.randomUUID(), orderId, UUID.randomUUID(), UUID.randomUUID(),
            sku, new BigDecimal(unitPrice), quantity, new BigDecimal(lineTotal));
    }
}
