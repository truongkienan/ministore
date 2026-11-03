package com.ministore.order;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Cancellation, by the customer and by staff — TASK-098.
 *
 * Real signed tokens on both chains, as TASK-096 Stage D established, because
 * the two paths differ in who may do what and a mocked principal cannot show
 * that.
 *
 * The saga's own cancellation path (reservation failed) is asserted in
 * CheckoutSagaTest, where the rest of that flow lives.
 */
@AutoConfigureMockMvc
@TestPropertySource(properties = {
    "spring.kafka.bootstrap-servers=localhost:1",
    "ministore.outbox.relay.enabled=false"
})
class OrderCancellationTest extends AbstractIntegrationTest {

    private static final String ORDERS = "/api/v1/orders";
    private static final String INTERNAL = "/api/v1/internal/orders";

    @Autowired private MockMvc mvc;

    private final UUID mine = UUID.randomUUID();
    private final UUID someoneElse = UUID.randomUUID();
    private final UUID staff = UUID.randomUUID();

    // ===================================================================
    //  The customer's own cancellation
    // ===================================================================

    @Test
    void aCustomerCanCancelTheirOwnPendingOrder() throws Exception {
        UUID orderId = insertOrder(mine, "PENDING");

        mvc.perform(post(ORDERS + "/" + orderId + "/cancel")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"Ordered the wrong size\"}")
                .header("Authorization", "Bearer " + customerToken(mine)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("CANCELLED"));

        assertThat(statusOf(orderId)).isEqualTo("CANCELLED");
    }

    /**
     * PAID and CONFIRMED are both cancellable by the customer. These are the
     * cases distributed-transactions.md says need "the hold released AND the
     * payment refunded" — the refund half is payment-service's and does not
     * exist, which is why TASK-098 is only partly deliverable.
     */
    @Test
    void aCustomerCanCancelAPaidOrAConfirmedOrder() throws Exception {
        UUID paid = insertOrder(mine, "PAID");
        UUID confirmed = insertOrder(mine, "CONFIRMED");

        for (UUID orderId : new UUID[] {paid, confirmed}) {
            mvc.perform(post(ORDERS + "/" + orderId + "/cancel")
                    .header("Authorization", "Bearer " + customerToken(mine)))
                .andExpect(status().isOk());
            assertThat(statusOf(orderId)).isEqualTo("CANCELLED");
        }
    }

    /**
     * THE NARROWER RULE, and the reason OrderCancellationService exists at all.
     *
     * OrderTransition PERMITS PROCESSING → CANCELLED — staff use that edge. But
     * PROCESSING means the warehouse is picking, so a customer stopping it from
     * the storefront is a race with a physical operation. The refusal is a
     * service-layer authorisation rule, not a state-machine change, and the
     * staff test below proves the edge still works for them.
     */
    @Test
    void aCustomerCannotCancelOnceTheWarehouseIsPicking() throws Exception {
        UUID orderId = insertOrder(mine, "PROCESSING");

        mvc.perform(post(ORDERS + "/" + orderId + "/cancel")
                .header("Authorization", "Bearer " + customerToken(mine)))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("ORDER_NOT_CANCELLABLE"));

        assertThat(statusOf(orderId)).isEqualTo("PROCESSING");
        assertThat(cancelledEvents()).isZero();
    }

    /**
     * "Returns are a separate business process, out of scope" —
     * distributed-transactions.md. The message says to contact support rather
     * than only refusing.
     */
    @Test
    void aShippedOrDeliveredOrderCannotBeCancelled() throws Exception {
        UUID shipped = insertOrder(mine, "SHIPPED");
        UUID delivered = insertOrder(mine, "DELIVERED");

        for (UUID orderId : new UUID[] {shipped, delivered}) {
            mvc.perform(post(ORDERS + "/" + orderId + "/cancel")
                    .header("Authorization", "Bearer " + customerToken(mine)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(
                    org.hamcrest.Matchers.containsString("support")));
        }
        assertThat(cancelledEvents()).isZero();
    }

    /**
     * A second cancel is a 409 with its OWN message. "You cannot cancel this" is
     * confusing when the thing the caller wants has already happened.
     */
    @Test
    void cancellingTwiceSaysItIsAlreadyCancelled() throws Exception {
        UUID orderId = insertOrder(mine, "PENDING");
        String token = "Bearer " + customerToken(mine);

        mvc.perform(post(ORDERS + "/" + orderId + "/cancel").header("Authorization", token))
            .andExpect(status().isOk());

        mvc.perform(post(ORDERS + "/" + orderId + "/cancel").header("Authorization", token))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.message").value(
                org.hamcrest.Matchers.containsString("already cancelled")));

        // And exactly ONE event, not two.
        assertThat(cancelledEvents()).isEqualTo(1);
    }

    @Test
    void anotherCustomersOrderCannotBeCancelled() throws Exception {
        UUID theirs = insertOrder(someoneElse, "PENDING");

        mvc.perform(post(ORDERS + "/" + theirs + "/cancel")
                .header("Authorization", "Bearer " + customerToken(mine)))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("ORDER_NOT_OWNED"));

        assertThat(statusOf(theirs)).isEqualTo("PENDING");
        assertThat(cancelledEvents()).isZero();
    }

    /** The same 403, so the endpoint is not an oracle for which ids exist. */
    @Test
    void anOrderThatExistsNowhereIsAlsoForbidden() throws Exception {
        mvc.perform(post(ORDERS + "/" + UUID.randomUUID() + "/cancel")
                .header("Authorization", "Bearer " + customerToken(mine)))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("ORDER_NOT_OWNED"));
    }

    @Test
    void cancellingWithoutATokenIsUnauthorised() throws Exception {
        UUID orderId = insertOrder(mine, "PENDING");

        mvc.perform(post(ORDERS + "/" + orderId + "/cancel"))
            .andExpect(status().isUnauthorized());

        assertThat(statusOf(orderId)).isEqualTo("PENDING");
    }

    // ===================================================================
    //  The reason, and where it goes
    // ===================================================================

    /**
     * The customer's own words reach their own tracking timeline. No privacy
     * problem here — it is their text returning to them — which is exactly why
     * TASK-096 Stage A had to split the STAFF note out of this field.
     */
    @Test
    void theCustomersReasonAppearsOnTheirTrackingTimeline() throws Exception {
        UUID orderId = insertOrder(mine, "PENDING");

        mvc.perform(post(ORDERS + "/" + orderId + "/cancel")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"Found it cheaper elsewhere\"}")
                .header("Authorization", "Bearer " + customerToken(mine)))
            .andExpect(status().isOk());

        mvc.perform(get(ORDERS + "/" + orderId + "/tracking")
                .header("Authorization", "Bearer " + customerToken(mine)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.timeline[0].reason").value("Found it cheaper elsewhere"))
            .andExpect(jsonPath("$.timeline[0].changedBy").value("CUSTOMER"));
    }

    /** No body at all is fine, and the timeline gets a sentence rather than null. */
    @Test
    void cancellingWithNoReasonGetsADefaultOne() throws Exception {
        UUID orderId = insertOrder(mine, "PENDING");

        mvc.perform(post(ORDERS + "/" + orderId + "/cancel")
                .header("Authorization", "Bearer " + customerToken(mine)))
            .andExpect(status().isOk());

        assertThat(jdbc.queryForObject("""
            SELECT reason FROM order_status_history WHERE to_status = 'CANCELLED'
            """, String.class)).isEqualTo("Cancelled at your request.");
    }

    /** The @Size limit is reason's VARCHAR(255), so this is a 400 not a 500. */
    @Test
    void anOverLongReasonIsRejectedRatherThanFailingInPostgres() throws Exception {
        UUID orderId = insertOrder(mine, "PENDING");

        mvc.perform(post(ORDERS + "/" + orderId + "/cancel")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"" + "x".repeat(256) + "\"}")
                .header("Authorization", "Bearer " + customerToken(mine)))
            .andExpect(status().isBadRequest());

        assertThat(statusOf(orderId)).isEqualTo("PENDING");
    }

    // ===================================================================
    //  The event
    // ===================================================================

    @Test
    void cancellingQueuesExactlyOneOrderCancelledWithItsCode() throws Exception {
        UUID orderId = insertOrder(mine, "PENDING");

        mvc.perform(post(ORDERS + "/" + orderId + "/cancel")
                .header("Authorization", "Bearer " + customerToken(mine)))
            .andExpect(status().isOk());

        assertThat(cancelledEvents()).isEqualTo(1);
        assertThat(payload("reason")).isEqualTo("CUSTOMER_REQUESTED");
        assertThat(payload("cancelledBy")).isEqualTo("CUSTOMER");
        assertThat(payload("customerEmail")).isEqualTo("cancel@example.invalid");
    }

    /**
     * NO `items` FIELD, which is a deliberate departure from kafka-events.md.
     *
     * That document says the array exists "so inventory-service can release the
     * reservation without looking anything up" — and inventory-service
     * deliberately ignores it, releasing by order id instead, because what was
     * ordered and what is held can differ. The field would have no reader, and
     * order-service cannot honestly fill `warehouseId` anyway: it is on neither
     * `orders` nor `order_items`.
     *
     * jsonb_exists rather than the `?` operator — `?` is a JDBC placeholder.
     */
    @Test
    void theEventCarriesNoItemsArray() throws Exception {
        UUID orderId = insertOrder(mine, "PENDING");

        mvc.perform(post(ORDERS + "/" + orderId + "/cancel")
                .header("Authorization", "Bearer " + customerToken(mine)))
            .andExpect(status().isOk());

        assertThat(jdbc.queryForObject("""
            SELECT jsonb_exists(payload, 'items') FROM outbox_events
            WHERE event_type = 'OrderCancelled'
            """, Boolean.class)).isFalse();
    }

    /**
     * The status change and the event commit together, which
     * OrderCancelledPublisher's Propagation.MANDATORY enforces. A refused
     * cancellation therefore leaves no event — asserted above in every 409 case.
     */
    @Test
    void aRefusedCancellationQueuesNoEvent() throws Exception {
        UUID orderId = insertOrder(mine, "DELIVERED");

        mvc.perform(post(ORDERS + "/" + orderId + "/cancel")
                .header("Authorization", "Bearer " + customerToken(mine)))
            .andExpect(status().isConflict());

        assertThat(cancelledEvents()).isZero();
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM order_status_history", Integer.class)).isZero();
    }

    // ===================================================================
    //  Staff cancellation — the gap TASK-096 left
    // ===================================================================

    /**
     * THE GAP THIS TASK CLOSED. TASK-096's PATCH /status went straight through
     * OrderStatusService, so a staff cancellation set the status and published
     * NOTHING — inventory never heard, and the stock stayed held against an
     * order that looked cancelled to everyone but inventory.
     */
    @Test
    void aStaffCancellationAlsoQueuesOrderCancelled() throws Exception {
        UUID orderId = insertOrder(mine, "CONFIRMED");

        mvc.perform(patch(INTERNAL + "/" + orderId + "/status")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"CANCELLED\",\"reason\":\"We cannot fulfil this\","
                    + "\"internalNote\":\"Supplier cancelled on us\"}")
                .header("Authorization", "Bearer " + internalToken(staff, "order:update")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("CANCELLED"));

        assertThat(cancelledEvents()).isEqualTo(1);
        assertThat(payload("reason")).isEqualTo("STAFF_DECISION");
        assertThat(payload("cancelledBy")).isEqualTo(staff.toString());
    }

    /**
     * THE ASYMMETRY, in one test. The same PROCESSING order that a customer
     * cannot cancel, staff can — which is why the narrower rule lives in the
     * service and not in OrderTransition.
     */
    @Test
    void staffCanCancelAProcessingOrderThatACustomerCannot() throws Exception {
        UUID orderId = insertOrder(mine, "PROCESSING");

        mvc.perform(post(ORDERS + "/" + orderId + "/cancel")
                .header("Authorization", "Bearer " + customerToken(mine)))
            .andExpect(status().isConflict());

        mvc.perform(patch(INTERNAL + "/" + orderId + "/status")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"CANCELLED\",\"reason\":\"Stopped before dispatch\"}")
                .header("Authorization", "Bearer " + internalToken(staff, "order:update")))
            .andExpect(status().isOk());

        assertThat(statusOf(orderId)).isEqualTo("CANCELLED");
        assertThat(cancelledEvents()).isEqualTo(1);
    }

    /** A non-cancel staff transition must NOT queue an OrderCancelled. */
    @Test
    void aStaffTransitionThatIsNotACancellationQueuesNoOrderCancelled() throws Exception {
        UUID orderId = insertOrder(mine, "CONFIRMED");

        mvc.perform(patch(INTERNAL + "/" + orderId + "/status")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"PROCESSING\"}")
                .header("Authorization", "Bearer " + internalToken(staff, "order:update")))
            .andExpect(status().isOk());

        assertThat(cancelledEvents()).isZero();
    }

    /**
     * Routing CANCELLED through a different service must not lose the audit
     * trail TASK-096 Stage B built — the STAFF check lives in
     * OrderStatusService.transition, which both paths still call.
     */
    @Test
    void aStaffCancellationIsStillAudited() throws Exception {
        UUID orderId = insertOrder(mine, "CONFIRMED");

        mvc.perform(patch(INTERNAL + "/" + orderId + "/status")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"CANCELLED\",\"reason\":\"no stock\","
                    + "\"internalNote\":\"absorbed the cost\"}")
                .header("Authorization", "Bearer " + internalToken(staff, "order:update")))
            .andExpect(status().isOk());

        assertThat(jdbc.queryForObject("""
            SELECT count(*) FROM outbox_events WHERE aggregate_type = 'AUDIT'
            """, Integer.class)).isEqualTo(1);
    }

    /** The state machine still refuses SHIPPED, even for staff. */
    @Test
    void staffCannotCancelAShippedOrderEither() throws Exception {
        UUID orderId = insertOrder(mine, "SHIPPED");

        mvc.perform(patch(INTERNAL + "/" + orderId + "/status")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"CANCELLED\",\"reason\":\"too late\"}")
                .header("Authorization", "Bearer " + internalToken(staff, "order:update")))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("ILLEGAL_STATUS_TRANSITION"));

        assertThat(statusOf(orderId)).isEqualTo("SHIPPED");
        assertThat(cancelledEvents()).isZero();
    }

    // ===================================================================
    //  Fixtures
    // ===================================================================

    private Integer cancelledEvents() {
        return jdbc.queryForObject(
            "SELECT count(*) FROM outbox_events WHERE event_type = 'OrderCancelled'",
            Integer.class);
    }

    private String payload(String field) {
        return jdbc.queryForObject(
            "SELECT payload->>? FROM outbox_events WHERE event_type = 'OrderCancelled'",
            String.class, field);
    }

    private String statusOf(UUID orderId) {
        return jdbc.queryForObject("SELECT status FROM orders WHERE id = ?",
            String.class, orderId);
    }

    private UUID insertOrder(UUID customerId, String status) {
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
            VALUES (?, ?, ?, ?, 'cancel@example.invalid', 'Cancel Probe', ?, 'COD', 'VND',
                    125.0000, 0.0000, 0.0000, 125.0000,
                    'Cancel Recipient', '0900000000', '1 Cancel Street',
                    'Cancel Ward', 'Cancel Province', 'Vietnam', ?)
            """,
            id, "MS-C-" + suffix, "key-" + suffix, customerId, status,
            java.sql.Timestamp.from(Instant.now().minus(1, ChronoUnit.DAYS)));

        return id;
    }
}
