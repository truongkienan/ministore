package com.ministore.customer;

import com.ministore.customer.client.AddressHierarchyClient;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The dashboard's customer lookup — TASK-205.
 *
 * THE FIRST REQUEST customer-service's INTERNAL CHAIN HAS EVER SERVED, because
 * that chain is new in this task. Until now `application.yml` said "nothing in
 * this service answers to a dashboard token" and it was true.
 *
 * REAL SIGNED TOKENS IN A REAL Authorization HEADER, not
 * `SecurityMockMvcRequestPostProcessors.jwt()` — which is why this class looks
 * different from `CustomerProfileTest` beside it. `jwt()` installs an
 * already-authenticated token and never invokes the decoder, so a suite built on
 * it cannot tell a working signature check from an absent one. The central claim
 * of this task is that a storefront token cannot reach these endpoints, and that
 * claim lives entirely in the decoder.
 *
 * WHAT THIS CLASS IS REALLY FOR, beyond the happy path:
 *
 *   - The two account domains stay separated, asserted THREE ways: a customer
 *     token is refused, a token signed with the CUSTOMER key but shaped like an
 *     internal one is refused, and the customer endpoints still work.
 *   - The search's `cast(:x as string) is null` pattern RUNS. `OrderRepository`
 *     records PostgreSQL refusing to type exactly this shape.
 *   - Wildcards are STRIPPED, not escaped. v11.x records Hibernate emitting
 *     `like ? escape ''` — an empty escape character, meaning no escape
 *     processing — so a staff member searching "%" matched every row while
 *     appearing to filter.
 */
@AutoConfigureMockMvc
class InternalCustomerApiTest extends AbstractIntegrationTest {

    private static final String INTERNAL = "/api/v1/internal/customers";
    private static final String CUSTOMERS = "/api/v1/customers";

    private static final String READ = "customer:read";

    @Autowired private MockMvc mvc;

    /** Never called here; unreachable in tests, so a forgotten mock fails loudly. */
    @MockitoBean private AddressHierarchyClient addresses;

    private final UUID staff = UUID.randomUUID();

    // ===================================================================
    //  That the query RUNS, and returns the shape the dashboard expects
    // ===================================================================

    /**
     * THE test this class exists for first.
     *
     * The search uses `(cast(:x as string) is null or ...)`, which is the shape
     * `OrderRepository` records PostgreSQL rejecting with "could not determine
     * data type of parameter" — it fired there on an Instant and strings
     * survived, but the explicit cast is why this cannot recur. Nothing about it
     * compiles differently if the JPQL is wrong; it throws at first execution.
     */
    @Test
    void theListingRunsAndReturnsEveryCustomer() throws Exception {
        insert("alice@example.invalid", "Alice Probe", "0900000001", daysAgo(2));
        insert("bob@example.invalid", "Bob Probe", "0900000002", daysAgo(1));

        mvc.perform(get(INTERNAL)
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totalElements").value(2))
            .andExpect(jsonPath("$.content.length()").value(2))
            .andExpect(jsonPath("$.page").value(0));
    }

    /** Newest profile first, which is what `idx_customers_created_at` is for. */
    @Test
    void theListingIsNewestFirst() throws Exception {
        insert("old@example.invalid", "Old Profile", null, daysAgo(10));
        insert("new@example.invalid", "New Profile", null, daysAgo(1));

        mvc.perform(get(INTERNAL)
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.content[0].email").value("new@example.invalid"))
            .andExpect(jsonPath("$.content[1].email").value("old@example.invalid"));
    }

    /**
     * The fields a support agent needs, and the one they do not get.
     *
     * NO PASSWORD, NO LOCKOUT STATE, because this service holds neither:
     * credentials live in customer-auth-service's own database. Asserted rather
     * than assumed, because "the customer record" sounds like it would include
     * them.
     */
    @Test
    void theResponseCarriesContactDetailsAndNoCredentials() throws Exception {
        insert("alice@example.invalid", "Alice Probe", "0900000001", daysAgo(1));

        mvc.perform(get(INTERNAL)
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.content[0].email").value("alice@example.invalid"))
            .andExpect(jsonPath("$.content[0].fullName").value("Alice Probe"))
            .andExpect(jsonPath("$.content[0].phone").value("0900000001"))
            .andExpect(jsonPath("$.content[0].id").exists())
            .andExpect(jsonPath("$.content[0].createdAt").exists())
            .andExpect(jsonPath("$.content[0].password").doesNotExist())
            .andExpect(jsonPath("$.content[0].passwordHash").doesNotExist())
            .andExpect(jsonPath("$.content[0].status").doesNotExist());
    }

    // ===================================================================
    //  The filters
    // ===================================================================

    /** A PREFIX, and case-insensitive — see V3 for why prefix and not contains. */
    @Test
    void theEmailFilterMatchesAPrefixIgnoringCase() throws Exception {
        insert("alice@example.invalid", "Alice Probe", null, daysAgo(1));
        insert("bob@example.invalid", "Bob Probe", null, daysAgo(1));

        mvc.perform(get(INTERNAL).param("email", "ALI")
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totalElements").value(1))
            .andExpect(jsonPath("$.content[0].email").value("alice@example.invalid"));
    }

    /**
     * A PREFIX, NOT A CONTAINS, asserted in the negative — which is the half
     * that documents the limitation. A contains-search needs pg_trgm, which V3
     * deliberately does not add.
     */
    @Test
    void theEmailFilterDoesNotMatchTheMiddleOfAnAddress() throws Exception {
        insert("alice@example.invalid", "Alice Probe", null, daysAgo(1));

        mvc.perform(get(INTERNAL).param("email", "example.invalid")
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totalElements").value(0));
    }

    @Test
    void theNameFilterMatchesAPrefixIgnoringCase() throws Exception {
        insert("alice@example.invalid", "Alice Probe", null, daysAgo(1));
        insert("bob@example.invalid", "Bob Probe", null, daysAgo(1));

        mvc.perform(get(INTERNAL).param("name", "alice")
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totalElements").value(1))
            .andExpect(jsonPath("$.content[0].fullName").value("Alice Probe"));
    }

    /** EXACT, because `idx_customers_phone` is a plain btree on the raw column. */
    @Test
    void thePhoneFilterMatchesExactly() throws Exception {
        insert("alice@example.invalid", "Alice Probe", "0900000001", daysAgo(1));

        mvc.perform(get(INTERNAL).param("phone", "0900000001")
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totalElements").value(1));

        mvc.perform(get(INTERNAL).param("phone", "09000000")
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totalElements").value(0));
    }

    /** Filters combine, so a name and an email that disagree find nobody. */
    @Test
    void theFiltersCombine() throws Exception {
        insert("alice@example.invalid", "Alice Probe", null, daysAgo(1));

        mvc.perform(get(INTERNAL).param("email", "alice").param("name", "Bob")
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totalElements").value(0));
    }

    /**
     * A WILDCARD FINDS NOTHING, NOT EVERYTHING — the most consequential
     * assertion among the filters.
     *
     * `OrderRepository` records Hibernate emitting `like ? escape ''`, an EMPTY
     * escape character, which in PostgreSQL means no escape processing at all —
     * so escaping the user's `%` in Java silently did nothing and a staff member
     * searching "%" matched every order while appearing to filter. The service
     * STRIPS the wildcards instead, which cannot be defeated that way.
     *
     * "%" alone therefore becomes an empty term and is treated as no filter at
     * all; the discriminating case is "%@example" — which must match nothing,
     * because no address starts with a literal "@example".
     */
    @Test
    void aWildcardInTheSearchTermMatchesNothingRatherThanEverything() throws Exception {
        insert("alice@example.invalid", "Alice Probe", null, daysAgo(1));
        insert("bob@example.invalid", "Bob Probe", null, daysAgo(1));

        mvc.perform(get(INTERNAL).param("email", "%@example")
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totalElements").value(0));

        // And an underscore, which LIKE treats as "any single character".
        mvc.perform(get(INTERNAL).param("name", "_lice")
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totalElements").value(0));
    }

    /**
     * A blank filter is no filter, so an empty search box shows everyone.
     *
     * PHONE IS THE DISCRIMINATING FIELD HERE, and a break probe is why it is
     * included. `email` and `full_name` are NOT NULL, so a blank term reaching
     * the query as `lower(col) like '' || '%'` becomes `like '%'` and matches
     * every row anyway — the same answer as no filter at all. Removing their
     * blank check is therefore UNOBSERVABLE through this endpoint, and
     * `InternalCustomerService.prefix` says so rather than pretending otherwise.
     *
     * `phone` is different: it is matched with `=`, so a blank term becomes
     * `c.phone = ''`, which no row satisfies — the listing collapses to nobody
     * where it should show everybody. That break IS caught, by this test.
     */
    @Test
    void aBlankFilterIsTreatedAsAbsent() throws Exception {
        insert("alice@example.invalid", "Alice Probe", "0900000001", daysAgo(1));

        mvc.perform(get(INTERNAL)
                .param("email", "   ").param("name", "").param("phone", "   ")
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totalElements").value(1));
    }

    /** ?size=100000 must not pull the table. */
    @Test
    void thePageSizeIsClamped() throws Exception {
        insert("alice@example.invalid", "Alice Probe", null, daysAgo(1));

        mvc.perform(get(INTERNAL).param("size", "100000")
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.size").value(100));
    }

    // ===================================================================
    //  Detail
    // ===================================================================

    @Test
    void oneCustomerCanBeReadById() throws Exception {
        UUID id = insert("alice@example.invalid", "Alice Probe", "0900000001", daysAgo(1));

        mvc.perform(get(INTERNAL + "/" + id)
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.id").value(id.toString()))
            .andExpect(jsonPath("$.email").value("alice@example.invalid"));
    }

    /**
     * 404, NOT 403 — the opposite of the customer-facing side, and deliberately.
     *
     * TASK-080 answers 403 for somebody else's row so a customer cannot discover
     * which ids exist. A staff member with `customer:read` may ask that question
     * legitimately through the listing, so hiding it here would cost them the
     * ability to tell "no such customer" from "no permission".
     */
    @Test
    void anUnknownCustomerIsFourOhFour() throws Exception {
        mvc.perform(get(INTERNAL + "/" + UUID.randomUUID())
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isNotFound());
    }

    // ===================================================================
    //  THE TWO ACCOUNT DOMAINS — the reason this task needed a decision
    // ===================================================================

    /**
     * A CUSTOMER TOKEN CANNOT REACH THE STAFF ENDPOINTS.
     *
     * The single most important assertion in this file. customer-service now
     * serves both domains, so the guarantee has to hold inside one service
     * rather than between two — and it holds at the SIGNATURE: the internal
     * decoder is built from a different key pair, so the refusal happens before
     * the issuer, the audience or `@PreAuthorize` are reached.
     *
     * 401 rather than 403 because the token never authenticates at all.
     */
    @Test
    void aCustomerTokenIsRefusedByTheStaffEndpoints() throws Exception {
        insert("alice@example.invalid", "Alice Probe", null, daysAgo(1));

        mvc.perform(get(INTERNAL)
                .header("Authorization", bearer(customerToken(UUID.randomUUID()))))
            .andExpect(status().isUnauthorized());
    }

    /**
     * AND A FORGERY SHAPED LIKE AN INTERNAL TOKEN IS ALSO REFUSED.
     *
     * The previous test could pass merely because the issuer and audience
     * differ. This one signs with the CUSTOMER key while claiming the INTERNAL
     * issuer and audience, so every claim validator would be satisfied — only
     * the signature check stands between it and the data. That is the property
     * `authentication.md` means by "enforced by cryptography rather than by
     * remembering to write an `if`".
     */
    @Test
    void anInternalShapedTokenSignedWithTheCustomerKeyIsRefused() throws Exception {
        mvc.perform(get(INTERNAL)
                .header("Authorization", bearer(customerKeyedInternalToken(staff, READ))))
            .andExpect(status().isUnauthorized());
    }

    /**
     * AND THE CUSTOMER ENDPOINTS STILL WORK — the regression this task could
     * most easily have caused.
     *
     * Splitting one filter chain into two puts the customer chain second, where
     * it matches everything the internal matcher did not. If the order were
     * wrong, or the matcher too broad, the storefront would break silently in a
     * way no test of the new endpoint would notice.
     */
    @Test
    void theCustomerEndpointsStillAcceptACustomerToken() throws Exception {
        UUID customer = insert("alice@example.invalid", "Alice Probe", null, daysAgo(1));

        mvc.perform(get(CUSTOMERS + "/me")
                .header("Authorization", bearer(customerToken(customer))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.email").value("alice@example.invalid"));
    }

    /** And an internal token is refused on the CUSTOMER path, the mirror case. */
    @Test
    void anInternalTokenIsRefusedByTheCustomerEndpoints() throws Exception {
        mvc.perform(get(CUSTOMERS + "/me")
                .header("Authorization", bearer(internalToken(staff, READ))))
            .andExpect(status().isUnauthorized());
    }

    // ===================================================================
    //  Authorization
    // ===================================================================

    /**
     * `customer:read` IS REQUIRED. A valid dashboard token without it is
     * authenticated and unauthorised, which is 403 — and `@PreAuthorize` is
     * per-method, so an endpoint added to this controller later has no authority
     * by inheritance.
     */
    @Test
    void aDashboardTokenWithoutThePermissionIsForbidden() throws Exception {
        mvc.perform(get(INTERNAL)
                .header("Authorization", bearer(internalToken(staff, "order:read"))))
            .andExpect(status().isForbidden());
    }

    /**
     * A token with no `typ` maps NO authorities, so it is forbidden even
     * carrying the right `perms`. The converter chooses the claim by token type
     * on purpose: without that, a service token could borrow a human's
     * permission name or the reverse.
     */
    @Test
    void aTokenWithNoTypeMapsNoAuthorities() throws Exception {
        mvc.perform(get(INTERNAL)
                .header("Authorization", bearer(internalTokenWithoutTyp(staff, READ))))
            .andExpect(status().isForbidden());
    }

    /**
     * A SERVICE token's authorities come from `scopes`, not `perms` — accepted
     * because a machine-to-machine caller may legitimately need this read, and
     * refusing it would mean discovering that at the worst moment.
     */
    @Test
    void aServiceTokenWithTheScopeIsAccepted() throws Exception {
        insert("alice@example.invalid", "Alice Probe", null, daysAgo(1));

        mvc.perform(get(INTERNAL)
                .header("Authorization", bearer(internalServiceToken(staff, READ))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totalElements").value(1));
    }

    /** No token at all. The internal chain challenges rather than answering. */
    @Test
    void anAnonymousRequestIsRefused() throws Exception {
        mvc.perform(get(INTERNAL))
            .andExpect(status().isUnauthorized());
    }

    /**
     * AND THE CHALLENGE NAMES NO INTERNAL URL — the leak v11.31 recorded and
     * left unfixed, closed here.
     *
     * Spring Security 7 implements RFC 9728, so its entry point puts
     * `resource_metadata="http://localhost:8096/.well-known/oauth-protected-resource"`
     * into every `WWW-Authenticate` header. Spring Cloud Gateway rewrites Host
     * to the downstream service when it proxies, so a browser calling the
     * gateway on 8090 learned that customer-service answers on 8096 — from any
     * expired token.
     *
     * ASSERTED THROUGH THE REAL CHAIN, not just in `BearerChallengeTest`, and
     * that is the point: the unit test proves the entry point is clean, and this
     * proves THIS chain actually uses it. A chain that forgets the one-line
     * `.authenticationEntryPoint(...)` still leaks, and nothing else would say
     * so — `oauth2ResourceServer` takes no entry point from the context.
     *
     * Both paths are checked because they produce DIFFERENT headers: a missing
     * token gets a bare challenge, a malformed one gets the error detail too,
     * and the parameter was appended to both.
     */
    @Test
    void theChallengeNamesNoInternalHostOrPort() throws Exception {
        for (var request : java.util.List.of(
                get(INTERNAL),
                get(INTERNAL).header("Authorization", "Bearer not-a-real-token"))) {

            String challenge = mvc.perform(request)
                .andExpect(status().isUnauthorized())
                .andReturn()
                .getResponse()
                .getHeader("WWW-Authenticate");

            org.assertj.core.api.Assertions.assertThat(challenge)
                .as("the 401 challenge must not disclose which service answered, or where")
                .doesNotContain("resource_metadata")
                .doesNotContain(".well-known")
                .doesNotContain("8096");
        }
    }

    // ------------------------------------------------------------- helpers

    private static String bearer(String token) {
        return "Bearer " + token;
    }

    private static Instant daysAgo(int days) {
        return Instant.now().minus(days, ChronoUnit.DAYS);
    }

    /**
     * A customer row, inserted directly.
     *
     * `created_at` IS SET EXPLICITLY rather than left to its `DEFAULT now()`,
     * because the listing's order depends on it and two rows inserted in the
     * same millisecond would order arbitrarily — a once-in-a-while failure for a
     * reason nobody would find. TASK-204 shipped a test that was flaky by time
     * of day; this is the same class of care in a different dimension.
     */
    private UUID insert(String email, String fullName, String phone, Instant createdAt) {
        UUID id = UUID.randomUUID();

        jdbc.update("""
            INSERT INTO customers (id, email, full_name, phone, created_at, updated_at)
            VALUES (?, ?, ?, ?, ?, ?)
            """,
            id, email, fullName, phone,
            java.sql.Timestamp.from(createdAt),
            java.sql.Timestamp.from(createdAt));

        return id;
    }
}
