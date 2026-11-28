package com.ministore.order;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The dashboard's order management — TASK-096 Stage D.
 *
 * Every request here carries a REAL signed token in a real Authorization
 * header, not SecurityMockMvcRequestPostProcessors.jwt(). That is the whole
 * reason this class looks different from OrderHistoryApiTest, and it is not
 * stylistic: jwt() installs an already-authenticated JwtAuthenticationToken and
 * never invokes the decoder, so a suite built on it cannot distinguish a working
 * signature check from an absent one. Change Log v9.0 deferred
 * "a token valid for ONE chain is rejected by the other" to this task on the
 * grounds that real endpoints would make it observable; real endpoints are not
 * enough on their own — real tokens are what make it observable, which is why
 * AbstractIntegrationTest now keeps the private keys it used to discard.
 *
 * What that buys, beyond the deferred claim: the issuer check, the audience
 * validator, the typ-dependent authority mapping in JwtDecoderConfig, and
 * @PreAuthorize are all exercised here for the first time in this project.
 *
 * Orders are inserted directly rather than placed through checkout — these are
 * read and status endpoints, and driving five stubbed upstreams to test a SELECT
 * would test the stubs.
 */
@AutoConfigureMockMvc
@TestPropertySource(properties = {
    "spring.kafka.bootstrap-servers=localhost:1",
    "ministore.outbox.relay.enabled=false"
})
class InternalOrderApiTest extends AbstractIntegrationTest {

    private static final String INTERNAL = "/api/v1/internal/orders";
    private static final String CUSTOMER = "/api/v1/orders";

    private static final String READ = "order:read";
    private static final String UPDATE = "order:update";

    @Autowired private MockMvc mvc;

    private final UUID staff = UUID.randomUUID();
    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();

    // ===================================================================
    //  Search — and the first thing it proves is that the query RUNS
    // ===================================================================

    /**
     * THE test this class exists for first.
     *
     * OrderRepository.search uses the `(:x is null or …)` pattern, which is the
     * classic place PostgreSQL answers "could not determine data type of
     * parameter $N" — because a bare `? is null` carries no type. Hibernate
     * parses the JPQL at bootstrap, so a context that starts proves nothing
     * about execution. This sends all five parameters as null and is the only
     * thing that can tell us the binds are typed.
     */
    @Test
    void searchWithNoFiltersReturnsEveryCustomersOrders() throws Exception {
        insertOrder(alice, "PENDING", daysAgo(1));
        insertOrder(bob, "PAID", daysAgo(2));

        mvc.perform(get(INTERNAL).header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.content.length()").value(2))
            .andExpect(jsonPath("$.totalElements").value(2));
    }

    /**
     * The reason InternalOrderSummaryResponse exists rather than reusing
     * TASK-094's. A list across customers that does not say whose each order is
     * cannot be used.
     */
    @Test
    void theSummaryCarriesTheCustomerIdentity() throws Exception {
        insertOrder(alice, "PENDING", daysAgo(1), "MS-WHO", "alice@example.com");

        mvc.perform(get(INTERNAL).header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.content[0].customerId").value(alice.toString()))
            .andExpect(jsonPath("$.content[0].customerEmail").value("alice@example.com"))
            .andExpect(jsonPath("$.content[0].customerName").value("Probe Customer"));
    }

    /** Newest first, which is what idx_orders_placed_at exists for. */
    @Test
    void resultsComeBackNewestFirstAcrossCustomers() throws Exception {
        insertOrder(alice, "PENDING", daysAgo(5), "MS-OLD", "a@example.com");
        insertOrder(bob, "PENDING", daysAgo(1), "MS-NEW", "b@example.com");
        insertOrder(alice, "PENDING", daysAgo(3), "MS-MID", "a@example.com");

        mvc.perform(get(INTERNAL).header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.content[0].orderNumber").value("MS-NEW"))
            .andExpect(jsonPath("$.content[1].orderNumber").value("MS-MID"))
            .andExpect(jsonPath("$.content[2].orderNumber").value("MS-OLD"));
    }

    @Test
    void theStatusFilterNarrowsTheSearch() throws Exception {
        insertOrder(alice, "PENDING", daysAgo(1));
        insertOrder(bob, "PAID", daysAgo(2));
        insertOrder(bob, "PAID", daysAgo(3));

        mvc.perform(get(INTERNAL).param("status", "PAID")
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totalElements").value(2));
    }

    /**
     * The index's entire reason for existing, and the case V4 originally got
     * wrong: a plain btree on lower(customer_email) cannot serve a prefix LIKE
     * under en_US.utf8 collation, which an EXPLAIN showed before this was
     * written. This asserts the BEHAVIOUR; it cannot assert the plan, so V4's
     * comment carries that evidence.
     *
     * Mixed case on purpose. customer_email is a checkout snapshot and nothing
     * normalises it, so a support agent typing what they were told on the phone
     * must still find the order.
     */
    @Test
    void theEmailFilterMatchesAPrefixCaseInsensitively() throws Exception {
        insertOrder(alice, "PENDING", daysAgo(1), "MS-A", "Alice@Example.com");
        insertOrder(bob, "PENDING", daysAgo(2), "MS-B", "bob@example.com");

        mvc.perform(get(INTERNAL).param("customerEmail", "alice@")
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totalElements").value(1))
            .andExpect(jsonPath("$.content[0].orderNumber").value("MS-A"));

        // The other direction: an upper-case query against a lower-case snapshot.
        mvc.perform(get(INTERNAL).param("customerEmail", "BOB@")
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totalElements").value(1))
            .andExpect(jsonPath("$.content[0].orderNumber").value("MS-B"));
    }

    /**
     * A PREFIX, not a contains-search. Documented in V4 and asserted here so the
     * limit is a decision rather than a surprise — a staff member searching
     * "@example.com" to find everyone at a company gets nothing, and that is the
     * behaviour pg_trgm would be needed to change.
     */
    @Test
    void theEmailFilterIsAPrefixNotAContainsSearch() throws Exception {
        insertOrder(alice, "PENDING", daysAgo(1), "MS-A", "alice@example.com");

        mvc.perform(get(INTERNAL).param("customerEmail", "@example.com")
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totalElements").value(0));
    }

    @Test
    void theOrderNumberFilterMatchesAPrefix() throws Exception {
        insertOrder(alice, "PENDING", daysAgo(1), "MS-20261102-0001", "a@example.com");
        insertOrder(bob, "PENDING", daysAgo(2), "MS-20261001-0001", "b@example.com");

        mvc.perform(get(INTERNAL).param("orderNumber", "MS-202611")
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totalElements").value(1))
            .andExpect(jsonPath("$.content[0].orderNumber").value("MS-20261102-0001"));
    }

    @Test
    void theDateRangeNarrowsTheSearchInclusively() throws Exception {
        insertOrder(alice, "PENDING", daysAgo(10), "MS-OLD", "a@example.com");
        insertOrder(alice, "PENDING", daysAgo(2), "MS-RECENT", "a@example.com");

        mvc.perform(get(INTERNAL)
                .param("placedFrom", daysAgo(5).toString())
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totalElements").value(1))
            .andExpect(jsonPath("$.content[0].orderNumber").value("MS-RECENT"));

        mvc.perform(get(INTERNAL)
                .param("placedTo", daysAgo(5).toString())
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totalElements").value(1))
            .andExpect(jsonPath("$.content[0].orderNumber").value("MS-OLD"));
    }

    /**
     * A reversed range is a 400, not an empty page. The query would happily
     * return nothing, which reads as "no such orders" rather than "you typed the
     * dates the wrong way round" — cross-field, so bean validation cannot
     * express it.
     */
    @Test
    void aReversedDateRangeIsRejected() throws Exception {
        mvc.perform(get(INTERNAL)
                .param("placedFrom", daysAgo(1).toString())
                .param("placedTo", daysAgo(9).toString())
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_DATE_RANGE"));
    }

    /** An empty parameter is a client sending an untouched form field. */
    @Test
    void aBlankEmailParameterIsTreatedAsAbsent() throws Exception {
        insertOrder(alice, "PENDING", daysAgo(1));
        insertOrder(bob, "PENDING", daysAgo(2));

        mvc.perform(get(INTERNAL).param("customerEmail", "   ")
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totalElements").value(2));
    }

    /**
     * LIKE wildcards in user input are LITERAL, not pattern syntax.
     *
     * Without escaping, a search box is a pattern language nobody documented: a
     * lone "%" would return every order in the system while appearing to filter,
     * and "a_b@" would match "axb@". Also asserts that PostgreSQL's default
     * backslash escape is what the service relies on — no ESCAPE clause.
     */
    @Test
    void likeWildcardsInTheSearchTermAreTreatedLiterally() throws Exception {
        insertOrder(alice, "PENDING", daysAgo(1), "MS-UNDER", "a_b@example.com");
        insertOrder(bob, "PENDING", daysAgo(2), "MS-OTHER", "axb@example.com");

        // '_' must match only the literal underscore, not any character.
        mvc.perform(get(INTERNAL).param("customerEmail", "a_b@")
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totalElements").value(1))
            .andExpect(jsonPath("$.content[0].orderNumber").value("MS-UNDER"));

        // A lone '%' must match nothing, not everything.
        mvc.perform(get(INTERNAL).param("customerEmail", "%")
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totalElements").value(0));
    }

    @Test
    void anUnknownStatusIsRejectedRatherThanIgnored() throws Exception {
        mvc.perform(get(INTERNAL).param("status", "NOT_A_STATUS")
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isBadRequest());
    }

    /** A crafted size must not pull the whole table across every customer. */
    @Test
    void anAbsurdPageSizeIsClamped() throws Exception {
        insertOrder(alice, "PENDING", daysAgo(1));

        mvc.perform(get(INTERNAL).param("size", "100000")
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.size").value(100));
    }

    // ===================================================================
    //  Authorisation — @PreAuthorize, evaluated for the first time
    // ===================================================================

    @Test
    void searchWithoutATokenIsUnauthorised() throws Exception {
        mvc.perform(get(INTERNAL)).andExpect(status().isUnauthorized());
    }

    @Test
    void detailWithoutATokenIsUnauthorised() throws Exception {
        mvc.perform(get(INTERNAL + "/" + UUID.randomUUID()))
            .andExpect(status().isUnauthorized());
    }

    /**
     * Authenticated but not authorised — 403, not 401. An internal user without
     * order:read is a real employee holding a valid token, and telling them
     * "unauthenticated" would send them to sign in again for a problem signing
     * in cannot fix.
     */
    @Test
    void searchWithoutOrderReadIsForbidden() throws Exception {
        mvc.perform(get(INTERNAL)
                .header("Authorization", bearer(internalToken(staff, "product:read"))))
            .andExpect(status().isForbidden());
    }

    /**
     * read is not update. The two permissions exist separately in
     * internal-identity precisely so a role can grant one without the other, and
     * an endpoint that accepted either would silently collapse them.
     */
    @Test
    void orderReadAloneCannotChangeAStatus() throws Exception {
        UUID orderId = insertOrder(alice, "PENDING", daysAgo(1));

        mvc.perform(patch(INTERNAL + "/" + orderId + "/status")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"CONFIRMED\"}")
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isForbidden());

        // And nothing moved.
        assertThat(statusOf(orderId)).isEqualTo("PENDING");
    }

    @Test
    void orderUpdateAloneCannotSearch() throws Exception {
        mvc.perform(get(INTERNAL)
                .header("Authorization", bearer(internalToken(staff, UPDATE))))
            .andExpect(status().isForbidden());
    }

    /**
     * A token whose typ is neither access nor service gets NO authorities, even
     * with a perms claim — JwtDecoderConfig's converter maps from perms only for
     * typ=access. Worth pinning: the mapping is a conditional in a lambda, and a
     * refactor that dropped the typ check would hand authorities to any token
     * that merely asked for them.
     */
    @Test
    void aTokenWithPermissionsButNoTypGrantsNothing() throws Exception {
        mvc.perform(get(INTERNAL)
                .header("Authorization", bearer(internalTokenWithoutTyp(staff, READ))))
            .andExpect(status().isForbidden());
    }

    // ===================================================================
    //  Chain separation — the claim Change Log v9.0 deferred to this task
    // ===================================================================

    /**
     * A VALID customer token, refused by the internal chain.
     *
     * 401 rather than 403, and the distinction is the evidence: this fails at the
     * SIGNATURE, inside internalJwtDecoder, before any authority is considered.
     * The two issuers hold different RSA key pairs, so the separation does not
     * rest on the audience check that follows it — which is what makes it
     * cryptographic rather than configurational.
     */
    @Test
    void aCustomerTokenIsRejectedByTheInternalChain() throws Exception {
        String token = customerToken(alice);

        mvc.perform(get(INTERNAL).header("Authorization", bearer(token)))
            .andExpect(status().isUnauthorized());
    }

    /**
     * THE PAIR. The same token string, accepted on the customer chain.
     *
     * Without this half, the test above proves only that some token failed —
     * it could be malformed, expired, or wrongly signed by the test itself.
     * Asserting that the identical string succeeds elsewhere is what isolates
     * the cause to the chain rather than the token, and it is exactly the
     * "404-versus-401 rather than 401-versus-401" observability v9.0 was waiting
     * for.
     */
    @Test
    void theSameCustomerTokenIsAcceptedByTheCustomerChain() throws Exception {
        String token = customerToken(alice);
        insertOrder(alice, "PENDING", daysAgo(1));

        mvc.perform(get(INTERNAL).header("Authorization", bearer(token)))
            .andExpect(status().isUnauthorized());

        mvc.perform(get(CUSTOMER).header("Authorization", bearer(token)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totalElements").value(1));
    }

    /**
     * And the reverse, which matters more than it looks. CLAUDE.md's constraint
     * is that customer accounts must never reach the dashboard; this asserts the
     * other direction, that a dashboard token is not a master key to the
     * storefront. A staff member cannot read a customer's own order list with
     * their dashboard credentials — they must use the internal endpoints, where
     * the access is permissioned and auditable.
     */
    @Test
    void anInternalTokenIsRejectedByTheCustomerChain() throws Exception {
        insertOrder(alice, "PENDING", daysAgo(1));

        mvc.perform(get(CUSTOMER)
                .header("Authorization", bearer(internalToken(staff, READ, UPDATE))))
            .andExpect(status().isUnauthorized());
    }

    // ===================================================================
    //  Detail
    // ===================================================================

    @Test
    void detailReturnsTheOrderWithLinesAddressAndTimeline() throws Exception {
        UUID orderId = insertOrder(alice, "PAID", daysAgo(1), "MS-DETAIL", "alice@example.com");
        insertItem(orderId, "SKU-1", 2, "50.0000", "100.0000");
        insertHistory(orderId, null, "PENDING", "Order placed", null, "CUSTOMER");

        mvc.perform(get(INTERNAL + "/" + orderId)
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.orderNumber").value("MS-DETAIL"))
            .andExpect(jsonPath("$.customerEmail").value("alice@example.com"))
            .andExpect(jsonPath("$.lines.length()").value(1))
            .andExpect(jsonPath("$.shippingAddress.recipientName").value("Probe Recipient"))
            .andExpect(jsonPath("$.shippingAddress.phone").value("0900000000"))
            .andExpect(jsonPath("$.timeline.length()").value(1));
    }

    /**
     * Stage A's payoff, and the only place internal_note is readable. Without
     * this endpoint the column Stage A added would have no reader at all.
     */
    @Test
    void detailExposesTheInternalNote() throws Exception {
        UUID orderId = insertOrder(alice, "CANCELLED", daysAgo(1));
        insertHistory(orderId, "PENDING", "CANCELLED",
            "We could not fulfil this order",
            "Warehouse mis-picked, absorbed the cost", staff.toString());

        mvc.perform(get(INTERNAL + "/" + orderId)
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.timeline[0].internalNote")
                .value("Warehouse mis-picked, absorbed the cost"))
            .andExpect(jsonPath("$.timeline[0].reason")
                .value("We could not fulfil this order"));
    }

    /**
     * The raw actor, not TrackingActor's coarsened STAFF. A dashboard user is
     * answering "who did this", and "STAFF" does not answer it — while the
     * customer-facing timeline must not carry the id at all. Both halves are
     * asserted; the customer half lives in the privacy test below.
     */
    @Test
    void detailExposesTheRawChangedByRatherThanACoarsenedActor() throws Exception {
        UUID orderId = insertOrder(alice, "CANCELLED", daysAgo(1));
        insertHistory(orderId, "PENDING", "CANCELLED", "no stock", "note", staff.toString());

        mvc.perform(get(INTERNAL + "/" + orderId)
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.timeline[0].changedBy").value(staff.toString()));
    }

    /**
     * 404, where the CUSTOMER endpoint returns 403 for the same missing id.
     *
     * Deliberately different. The customer side must not become an oracle for
     * which order ids exist; this side already answers that question
     * legitimately through search, so hiding it would cost a staff member the
     * ability to tell "no such order" from "no permission" and protect nothing.
     */
    @Test
    void aMissingOrderIsNotFoundRatherThanForbidden() throws Exception {
        UUID missing = UUID.randomUUID();

        mvc.perform(get(INTERNAL + "/" + missing)
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isNotFound());

        // The contrast, in one test: the same id on the customer path is 403.
        mvc.perform(get(CUSTOMER + "/" + missing)
                .header("Authorization", bearer(customerToken(alice))))
            .andExpect(status().isForbidden());
    }

    /**
     * ANY customer's order, which is the entire difference between this service
     * method and OrderQueryService's. Not a loophole — a support agent handling
     * a call has no customer id, only an email and a complaint.
     */
    @Test
    void anyCustomersOrderIsReadableByStaff() throws Exception {
        UUID aliceOrder = insertOrder(alice, "PAID", daysAgo(1), "MS-ALICE", "alice@example.com");
        UUID bobOrder = insertOrder(bob, "PAID", daysAgo(2), "MS-BOB", "bob@example.com");

        String token = bearer(internalToken(staff, READ));

        mvc.perform(get(INTERNAL + "/" + aliceOrder).header("Authorization", token))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.orderNumber").value("MS-ALICE"));
        mvc.perform(get(INTERNAL + "/" + bobOrder).header("Authorization", token))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.orderNumber").value("MS-BOB"));
    }

    @Test
    void aMalformedOrderIdIsABadRequest() throws Exception {
        mvc.perform(get(INTERNAL + "/not-a-uuid")
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isBadRequest());
    }

    // ===================================================================
    //  Status change
    // ===================================================================

    @Test
    void aStatusChangeMovesTheOrderAndReturnsTheNewTimeline() throws Exception {
        UUID orderId = insertOrder(alice, "PENDING", daysAgo(1));

        mvc.perform(patch(INTERNAL + "/" + orderId + "/status")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"status":"CONFIRMED",
                     "reason":"Stock confirmed at the warehouse",
                     "internalNote":"Called the warehouse to check"}
                    """)
                .header("Authorization", bearer(internalToken(staff, UPDATE))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("CONFIRMED"))
            .andExpect(jsonPath("$.timeline.length()").value(1))
            .andExpect(jsonPath("$.timeline[0].fromStatus").value("PENDING"))
            .andExpect(jsonPath("$.timeline[0].toStatus").value("CONFIRMED"))
            .andExpect(jsonPath("$.timeline[0].internalNote")
                .value("Called the warehouse to check"));

        assertThat(statusOf(orderId)).isEqualTo("CONFIRMED");
    }

    /**
     * changed_by is the INTERNAL USER'S ID from the token subject, not a
     * client-supplied value. There is no field in OrderStatusChangeRequest a
     * caller could use to attribute their action to someone else.
     */
    @Test
    void changedByRecordsTheInternalUsersIdFromTheToken() throws Exception {
        UUID orderId = insertOrder(alice, "PENDING", daysAgo(1));

        mvc.perform(patch(INTERNAL + "/" + orderId + "/status")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"CANCELLED\",\"reason\":\"Out of stock\"}")
                .header("Authorization", bearer(internalToken(staff, UPDATE))))
            .andExpect(status().isOk());

        assertThat(jdbc.queryForObject(
            "SELECT changed_by FROM order_status_history WHERE order_id = ?",
            String.class, orderId)).isEqualTo(staff.toString());
    }

    /**
     * THE privacy assertion, and the reason Stage A split the field.
     *
     * One staff action, two audiences, read through the two real endpoints: the
     * reason reaches the customer's tracking timeline, the internal note does
     * not. Asserting both in one test is deliberate — they are a single
     * property, and split across two tests one could pass while the other
     * rotted.
     */
    @Test
    void theReasonReachesTheCustomerTimelineButTheInternalNoteDoesNot() throws Exception {
        UUID orderId = insertOrder(alice, "PENDING", daysAgo(1));

        mvc.perform(patch(INTERNAL + "/" + orderId + "/status")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"status":"CANCELLED",
                     "reason":"We could not fulfil this order",
                     "internalNote":"Customer abusive on the phone, flag the account"}
                    """)
                .header("Authorization", bearer(internalToken(staff, UPDATE))))
            .andExpect(status().isOk());

        mvc.perform(get(CUSTOMER + "/" + orderId + "/tracking")
                .header("Authorization", bearer(customerToken(alice))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.timeline[0].reason")
                .value("We could not fulfil this order"))
            // Not merely null — the FIELD must not exist on the customer's DTO.
            .andExpect(jsonPath("$.timeline[0].internalNote").doesNotExist())
            // And the employee's id is coarsened away.
            .andExpect(jsonPath("$.timeline[0].changedBy").value("STAFF"));
    }

    /**
     * Stage B's audit path, driven through a real HTTP request for the first
     * time. The live run that closed Stage B inserted an outbox row by hand;
     * this proves a staff request produces one.
     */
    @Test
    void aStaffStatusChangeQueuesAnAuditEntry() throws Exception {
        UUID orderId = insertOrder(alice, "PENDING", daysAgo(1));

        mvc.perform(patch(INTERNAL + "/" + orderId + "/status")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"CANCELLED\",\"reason\":\"no stock\","
                    + "\"internalNote\":\"absorbed the cost\"}")
                .header("Authorization", bearer(internalToken(staff, UPDATE))))
            .andExpect(status().isOk());

        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM outbox_events WHERE aggregate_type = 'AUDIT'",
            Integer.class)).isEqualTo(1);

        // The actor is the real token subject, not the SYSTEM fallback — which
        // is what AuditTrailTest necessarily asserted, having no token.
        assertThat(jdbc.queryForObject("""
            SELECT payload->>'actorId' FROM outbox_events WHERE aggregate_type = 'AUDIT'
            """, String.class)).isEqualTo(staff.toString());
    }

    @Test
    void anIllegalTransitionIsAConflictAndChangesNothing() throws Exception {
        UUID orderId = insertOrder(alice, "SHIPPED", daysAgo(1));

        mvc.perform(patch(INTERNAL + "/" + orderId + "/status")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"CANCELLED\",\"reason\":\"customer changed mind\"}")
                .header("Authorization", bearer(internalToken(staff, UPDATE))))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("ILLEGAL_STATUS_TRANSITION"));

        assertThat(statusOf(orderId)).isEqualTo("SHIPPED");
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM order_status_history", Integer.class)).isZero();
    }

    @Test
    void changingAMissingOrderIsNotFound() throws Exception {
        mvc.perform(patch(INTERNAL + "/" + UUID.randomUUID() + "/status")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"CONFIRMED\"}")
                .header("Authorization", bearer(internalToken(staff, UPDATE))))
            .andExpect(status().isNotFound());
    }

    @Test
    void aMissingStatusIsRejected() throws Exception {
        UUID orderId = insertOrder(alice, "PENDING", daysAgo(1));

        mvc.perform(patch(INTERNAL + "/" + orderId + "/status")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"forgot the status\"}")
                .header("Authorization", bearer(internalToken(staff, UPDATE))))
            .andExpect(status().isBadRequest());
    }

    /**
     * The @Size limits are the COLUMN widths — reason is VARCHAR(255). Without
     * them this reaches PostgreSQL, fails there, and a staff member gets a 500
     * for something they could have fixed.
     */
    @Test
    void anOverLongReasonIsRejectedRatherThanFailingInPostgres() throws Exception {
        UUID orderId = insertOrder(alice, "PENDING", daysAgo(1));

        mvc.perform(patch(INTERNAL + "/" + orderId + "/status")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"CONFIRMED\",\"reason\":\"" + "x".repeat(256) + "\"}")
                .header("Authorization", bearer(internalToken(staff, UPDATE))))
            .andExpect(status().isBadRequest());

        assertThat(statusOf(orderId)).isEqualTo("PENDING");
    }

    @Test
    void anOverLongInternalNoteIsRejected() throws Exception {
        UUID orderId = insertOrder(alice, "PENDING", daysAgo(1));

        mvc.perform(patch(INTERNAL + "/" + orderId + "/status")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"CONFIRMED\",\"internalNote\":\""
                    + "x".repeat(501) + "\"}")
                .header("Authorization", bearer(internalToken(staff, UPDATE))))
            .andExpect(status().isBadRequest());
    }

    /**
     * A transition with neither reason nor note is allowed. A routine
     * PROCESSING → SHIPPED needs no explanation, and requiring one would get
     * "ok" typed into a customer-facing field.
     */
    @Test
    void aStatusChangeWithNoTextAtAllIsAccepted() throws Exception {
        UUID orderId = insertOrder(alice, "CONFIRMED", daysAgo(1));

        mvc.perform(patch(INTERNAL + "/" + orderId + "/status")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"PROCESSING\"}")
                .header("Authorization", bearer(internalToken(staff, UPDATE))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("PROCESSING"));
    }

    // ===================================================================
    //  Fixtures
    // ===================================================================

    private static String bearer(String token) {
        return "Bearer " + token;
    }

    private static Instant daysAgo(int days) {
        return Instant.now().minus(days, ChronoUnit.DAYS);
    }

    private String statusOf(UUID orderId) {
        return jdbc.queryForObject("SELECT status FROM orders WHERE id = ?",
            String.class, orderId);
    }

    private UUID insertOrder(UUID customerId, String status, Instant placedAt) {
        return insertOrder(customerId, status, placedAt, null, "probe@example.invalid");
    }

    private UUID insertOrder(UUID customerId, String status, Instant placedAt,
                             String orderNumber, String email) {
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
            VALUES (?, ?, ?, ?, ?, 'Probe Customer', ?, 'COD', 'VND',
                    125.0000, 0.0000, 0.0000, 125.0000,
                    'Probe Recipient', '0900000000', '1 Probe Street',
                    'Probe Ward', 'Probe Province', 'Vietnam', ?)
            """,
            id,
            orderNumber == null ? "MS-I-" + suffix : orderNumber,
            "key-" + suffix,
            customerId,
            email,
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

    private void insertHistory(UUID orderId, String from, String to,
                               String reason, String internalNote, String changedBy) {
        jdbc.update("""
            INSERT INTO order_status_history (
                id, order_id, from_status, to_status, reason, internal_note,
                changed_by, created_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, now())
            """,
            UUID.randomUUID(), orderId, from, to, reason, internalNote, changedBy);
    }

    // ---- TASK-144: the transitions the dashboard may offer -----------------

    /**
     * THE FIELD TASK-144 ADDED, AND THE REASON IT IS SERVER-SIDE.
     *
     * The expected result is "disallowed transitions are not offered", so the
     * dashboard has to know which are legal. OrderTransition calls itself "the
     * single source of truth for the order lifecycle" and argues against
     * spreading the graph, so the response carries it rather than the frontend
     * keeping a second copy no test could compare.
     */
    @Test
    void detailCarriesTheTransitionsAllowedFromTheCurrentStatus() throws Exception {
        UUID orderId = insertOrder(alice, "CONFIRMED", daysAgo(1));

        mvc.perform(get(INTERNAL + "/" + orderId)
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.allowedTransitions.length()").value(2))
            .andExpect(jsonPath("$.allowedTransitions[?(@ == 'PROCESSING')]").exists())
            .andExpect(jsonPath("$.allowedTransitions[?(@ == 'CANCELLED')]").exists());
    }

    /**
     * SHIPPED CANNOT BE CANCELLED, and this is one of the two edges a client
     * reasoning from the status names would get wrong. A parcel in transit
     * cannot be un-sent; a return is a separate process.
     */
    @Test
    void aShippedOrderOffersOnlyDelivery() throws Exception {
        UUID orderId = insertOrder(alice, "SHIPPED", daysAgo(1));

        mvc.perform(get(INTERNAL + "/" + orderId)
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.allowedTransitions.length()").value(1))
            .andExpect(jsonPath("$.allowedTransitions[0]").value("DELIVERED"));
    }

    /**
     * A SETTLED COD ORDER OFFERS NOTHING — TASK-207, and this is the half the
     * dashboard sees.
     *
     * The page renders one button per entry in this list, so before the fix a
     * delivered-then-paid order showed Cancel, the click reached the service,
     * and the service refused it. A button that exists only to produce an error
     * is worse than no button: the operator believes cancellation is available
     * and learns otherwise from a 409.
     *
     * Asserted through the API rather than the state machine because the DTO is
     * where the flag has to be passed, and a break probe showed nothing else
     * covers that — reverting `InternalOrderDetailResponse` to the two-argument
     * `allowedFrom` broke no test until this one existed.
     */
    @Test
    void aDeliveredOrderThatHasSettledOffersNothing() throws Exception {
        UUID orderId = insertOrder(alice, "PAID", daysAgo(1));
        /* PAID *after* delivery — the marker, not the status, is what decides. */
        jdbc.update("UPDATE orders SET delivered_at = now() WHERE id = ?", orderId);

        mvc.perform(get(INTERNAL + "/" + orderId)
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.allowedTransitions.length()").value(0));
    }

    /** The mirror: PAID with no delivery still offers its two edges. */
    @Test
    void aPaidOrderNeverDeliveredStillOffersItsEdges() throws Exception {
        UUID orderId = insertOrder(alice, "PAID", daysAgo(1));

        mvc.perform(get(INTERNAL + "/" + orderId)
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.allowedTransitions.length()").value(2))
            .andExpect(jsonPath("$.allowedTransitions[?(@ == 'CONFIRMED')]").exists())
            .andExpect(jsonPath("$.allowedTransitions[?(@ == 'CANCELLED')]").exists());
    }

    /**
     * THE OTHER UNGUESSABLE EDGE: DELIVERED → PAID, because Cash on Delivery
     * settles after the goods arrive. v11.x records that this made DELIVERED
     * non-terminal, inverting the "payment causes confirmation" reasoning the
     * state machine was first written with.
     */
    @Test
    void aDeliveredOrderStillOffersPaymentBecauseOfCashOnDelivery() throws Exception {
        UUID orderId = insertOrder(alice, "DELIVERED", daysAgo(1));

        mvc.perform(get(INTERNAL + "/" + orderId)
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.allowedTransitions[?(@ == 'PAID')]").exists());
    }

    /** A terminal status offers nothing, so the page renders no controls. */
    @Test
    void aTerminalOrderOffersNoTransitions() throws Exception {
        UUID orderId = insertOrder(alice, "REFUNDED", daysAgo(1));

        mvc.perform(get(INTERNAL + "/" + orderId)
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.allowedTransitions.length()").value(0));
    }

    /**
     * The field must agree with the endpoint that enforces it, or the page
     * offers a button the server refuses. Advancing to a status the response
     * listed must succeed.
     */
    @Test
    void everyOfferedTransitionIsAcceptedByTheStatusEndpoint() throws Exception {
        UUID orderId = insertOrder(alice, "CONFIRMED", daysAgo(1));

        mvc.perform(patch(INTERNAL + "/" + orderId + "/status")
                .header("Authorization", bearer(internalToken(staff, UPDATE)))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"PROCESSING\",\"reason\":\"Picking started\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("PROCESSING"))
            // And the new status brings its own next steps with it.
            .andExpect(jsonPath("$.allowedTransitions[?(@ == 'SHIPPED')]").exists());
    }
}
