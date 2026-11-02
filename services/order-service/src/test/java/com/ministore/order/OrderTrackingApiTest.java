package com.ministore.order;

import com.ministore.order.domain.OrderStatus;
import com.ministore.order.service.OrderStatusService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The tracking timeline, TASK-095.
 *
 * The expected result is "an ordered timeline with timestamps", so ordering is
 * asserted against transitions made in a known sequence rather than against
 * insertion order — and the timeline is built by OrderStatusService rather than
 * inserted, so these tests fail if the state machine ever stops writing one row
 * per change.
 *
 * The privacy assertions are the ones worth having. changed_by holds an internal
 * user id, and a raw id must never reach a customer-facing page.
 */
@AutoConfigureMockMvc
@TestPropertySource(properties = {
    "spring.kafka.bootstrap-servers=localhost:1",
    "ministore.outbox.relay.enabled=false"
})
class OrderTrackingApiTest extends AbstractIntegrationTest {

    private static final String ORDERS = "/api/v1/orders";

    @Autowired private MockMvc mvc;
    @Autowired private OrderStatusService statuses;

    private final UUID mine = UUID.randomUUID();
    private final UUID someoneElse = UUID.randomUUID();

    // -------------------------------------------------------------- the timeline

    @Test
    void theTimelineIsOrderedOldestFirstWithTimestamps() throws Exception {
        UUID orderId = insertOrder(mine, "PENDING", "MS-TRACK-1");

        statuses.transition(orderId, OrderStatus.PAID, "PaymentSucceeded", null, "SYSTEM");
        statuses.transition(orderId, OrderStatus.CONFIRMED, "Order accepted", null, "SYSTEM");
        statuses.transition(orderId, OrderStatus.PROCESSING, "Picking", null, "internal-user-7");

        mvc.perform(get(ORDERS + "/" + orderId + "/tracking").with(asCustomer(mine)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.orderNumber").value("MS-TRACK-1"))
            .andExpect(jsonPath("$.currentStatus").value("PROCESSING"))
            .andExpect(jsonPath("$.timeline.length()").value(3))
            // Oldest first — the index's ordering, not a sort applied in Java.
            .andExpect(jsonPath("$.timeline[0].toStatus").value("PAID"))
            .andExpect(jsonPath("$.timeline[1].toStatus").value("CONFIRMED"))
            .andExpect(jsonPath("$.timeline[2].toStatus").value("PROCESSING"))
            // Each step's from matches the previous step's to, which is what
            // makes the timeline readable rather than a set of statuses.
            .andExpect(jsonPath("$.timeline[0].fromStatus").value("PENDING"))
            .andExpect(jsonPath("$.timeline[1].fromStatus").value("PAID"))
            .andExpect(jsonPath("$.timeline[2].fromStatus").value("CONFIRMED"))
            .andExpect(jsonPath("$.timeline[0].occurredAt").exists())
            .andExpect(jsonPath("$.placedAt").exists());
    }

    /**
     * currentStatus is carried rather than derived from the last timeline entry.
     * A client should not read the last element of a list to answer "where is my
     * order" — and with an empty timeline there would be nothing to read.
     */
    @Test
    void anOrderWithNoTransitionsYetHasAnEmptyTimelineAndACurrentStatus() throws Exception {
        UUID orderId = insertOrder(mine, "PENDING", "MS-TRACK-2");

        mvc.perform(get(ORDERS + "/" + orderId + "/tracking").with(asCustomer(mine)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.currentStatus").value("PENDING"))
            .andExpect(jsonPath("$.timeline.length()").value(0));
    }

    /** The reason is the only explanation a customer gets for a cancellation. */
    @Test
    void theReasonIsCarriedThrough() throws Exception {
        UUID orderId = insertOrder(mine, "PENDING", "MS-TRACK-3");

        statuses.transition(orderId, OrderStatus.CANCELLED,
            "Out of stock at the warehouse", null, "internal-user-7");

        mvc.perform(get(ORDERS + "/" + orderId + "/tracking").with(asCustomer(mine)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.timeline[0].reason")
                .value("Out of stock at the warehouse"));
    }

    // ----------------------------------------------------------------- privacy

    /**
     * THE assertion this suite exists for. changed_by held "internal-user-7";
     * the response must say STAFF and must not contain the id anywhere.
     */
    @Test
    void anInternalUserIdNeverReachesTheCustomer() throws Exception {
        UUID orderId = insertOrder(mine, "PENDING", "MS-TRACK-4");

        statuses.transition(orderId, OrderStatus.CANCELLED, "Cancelled by support",
            null, "internal-user-7");

        mvc.perform(get(ORDERS + "/" + orderId + "/tracking").with(asCustomer(mine)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.timeline[0].changedBy").value("STAFF"))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                .content().string(org.hamcrest.Matchers.not(
                    org.hamcrest.Matchers.containsString("internal-user-7"))));
    }

    /**
     * The distinction a customer genuinely needs: seeing CANCELLED, did THEY
     * cancel it or did we.
     */
    @Test
    void theActorDistinguishesCustomerFromSystemFromStaff() throws Exception {
        UUID byCustomer = insertOrder(mine, "PENDING", "MS-TRACK-5");
        statuses.transition(byCustomer, OrderStatus.CANCELLED, "Changed my mind", null, "CUSTOMER");

        UUID bySystem = insertOrder(mine, "PENDING", "MS-TRACK-6");
        statuses.transition(bySystem, OrderStatus.PAID, "PaymentSucceeded", null, "SYSTEM");

        mvc.perform(get(ORDERS + "/" + byCustomer + "/tracking").with(asCustomer(mine)))
            .andExpect(jsonPath("$.timeline[0].changedBy").value("CUSTOMER"));

        mvc.perform(get(ORDERS + "/" + bySystem + "/tracking").with(asCustomer(mine)))
            .andExpect(jsonPath("$.timeline[0].changedBy").value("SYSTEM"));
    }

    /**
     * A null changed_by becomes STAFF, not SYSTEM. Over-attributing to a person
     * is a smaller lie than telling a customer nobody did something somebody
     * did — see TrackingActor.
     */
    @Test
    void anUnsetActorIsReportedAsStaffRatherThanSystem() throws Exception {
        UUID orderId = insertOrder(mine, "PENDING", "MS-TRACK-7");

        jdbc.update("""
            INSERT INTO order_status_history (id, order_id, from_status, to_status, reason, changed_by)
            VALUES (?, ?, 'PENDING', 'CANCELLED', 'legacy row', NULL)
            """, UUID.randomUUID(), orderId);

        mvc.perform(get(ORDERS + "/" + orderId + "/tracking").with(asCustomer(mine)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.timeline[0].changedBy").value("STAFF"));
    }

    /** No amounts, no lines, no address — this is "where is my order". */
    @Test
    void trackingCarriesNoFinancialOrAddressDetail() throws Exception {
        UUID orderId = insertOrder(mine, "PENDING", "MS-TRACK-8");

        mvc.perform(get(ORDERS + "/" + orderId + "/tracking").with(asCustomer(mine)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totalAmount").doesNotExist())
            .andExpect(jsonPath("$.lines").doesNotExist())
            .andExpect(jsonPath("$.shippingAddress").doesNotExist())
            .andExpect(jsonPath("$.customerEmail").doesNotExist());
    }

    /**
     * THE reason TASK-096 Stage A split the field.
     *
     * `reason` is customer-facing and must appear; `internalNote` is staff-only
     * and must not, under that name or any other. Asserted against the whole
     * response body rather than a named field, because the failure this guards
     * against is the note being serialised somewhere unexpected — which a
     * jsonPath on `$.timeline[0].internalNote` would not catch.
     */
    @Test
    void theInternalNoteNeverReachesTheCustomerWhileTheReasonDoes() throws Exception {
        UUID orderId = insertOrder(mine, "PENDING", "MS-TRACK-11");

        statuses.transition(orderId, OrderStatus.CANCELLED,
            "We could not fulfil this order",
            "Customer abusive on the phone, flag the account",
            "internal-user-7");

        mvc.perform(get(ORDERS + "/" + orderId + "/tracking").with(asCustomer(mine)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.timeline[0].reason")
                .value("We could not fulfil this order"))
            .andExpect(jsonPath("$.timeline[0].internalNote").doesNotExist())
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                .content().string(org.hamcrest.Matchers.not(
                    org.hamcrest.Matchers.containsString("abusive"))))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                .content().string(org.hamcrest.Matchers.not(
                    org.hamcrest.Matchers.containsString("flag the account"))));
    }

    /**
     * The note is persisted, not merely accepted and dropped. Without this, the
     * test above would pass against a transition that silently discarded it —
     * and TASK-096's audit pipeline has nothing to record.
     */
    @Test
    void theInternalNoteIsStoredEvenThoughItIsNeverPublished() throws Exception {
        UUID orderId = insertOrder(mine, "PENDING", "MS-TRACK-12");

        statuses.transition(orderId, OrderStatus.CANCELLED,
            "We could not fulfil this order",
            "Warehouse mis-picked, absorbed the cost",
            "internal-user-7");

        org.assertj.core.api.Assertions.assertThat(jdbc.queryForObject(
            "SELECT internal_note FROM order_status_history WHERE order_id = ?",
            String.class, orderId))
            .isEqualTo("Warehouse mis-picked, absorbed the cost");
    }

    /** Most transitions have no note at all, and null must not become "null". */
    @Test
    void aTransitionWithNoInternalNoteStoresNull() throws Exception {
        UUID orderId = insertOrder(mine, "PENDING", "MS-TRACK-13");

        statuses.transition(orderId, OrderStatus.PAID, "PaymentSucceeded", null, "SYSTEM");

        org.assertj.core.api.Assertions.assertThat(jdbc.queryForObject(
            "SELECT internal_note FROM order_status_history WHERE order_id = ?",
            String.class, orderId))
            .isNull();
    }

    // --------------------------------------------------------------- ownership

    @Test
    void anotherCustomersTrackingIsForbidden() throws Exception {
        UUID theirs = insertOrder(someoneElse, "PAID", "MS-TRACK-9");

        mvc.perform(get(ORDERS + "/" + theirs + "/tracking").with(asCustomer(mine)))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("ORDER_NOT_OWNED"));
    }

    /** The same 403, so the endpoint cannot be used to discover order ids. */
    @Test
    void trackingAnOrderThatExistsNowhereIsAlsoForbidden() throws Exception {
        mvc.perform(get(ORDERS + "/" + UUID.randomUUID() + "/tracking").with(asCustomer(mine)))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("ORDER_NOT_OWNED"));
    }

    /**
     * A foreign order's history must not be read at all, not merely withheld.
     * Ownership is established before the history query runs.
     */
    @Test
    void aForbiddenRequestLeaksNoTimelineContent() throws Exception {
        UUID theirs = insertOrder(someoneElse, "PENDING", "MS-TRACK-10");
        statuses.transition(theirs, OrderStatus.CANCELLED, "Their private reason", null, "CUSTOMER");

        mvc.perform(get(ORDERS + "/" + theirs + "/tracking").with(asCustomer(mine)))
            .andExpect(status().isForbidden())
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                .content().string(org.hamcrest.Matchers.not(
                    org.hamcrest.Matchers.containsString("Their private reason"))));
    }

    @Test
    void trackingWithoutATokenIsUnauthorised() throws Exception {
        mvc.perform(get(ORDERS + "/" + UUID.randomUUID() + "/tracking"))
            .andExpect(status().isUnauthorized());
    }

    // ------------------------------------------------------------- the fixtures

    private static RequestPostProcessor asCustomer(UUID customerId) {
        return jwt().jwt(j -> j.subject(customerId.toString()));
    }

    private UUID insertOrder(UUID customerId, String status, String orderNumber) {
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
            id, orderNumber, "key-" + suffix, customerId, status,
            java.sql.Timestamp.from(Instant.now().minus(1, ChronoUnit.DAYS)));

        return id;
    }
}
