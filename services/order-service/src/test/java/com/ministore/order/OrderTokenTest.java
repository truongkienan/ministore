package com.ministore.order;

import com.ministore.order.config.CustomerTokenProperties;
import com.ministore.order.config.InternalTokenProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Both of order-service's decoders refuse a bad token — TASK-161.
 *
 * ---------------------------------------------------------------------------
 * WHY THIS SERVICE FIRST, OF THE SIX LISTED GAPS.
 * ---------------------------------------------------------------------------
 * It is the only one carrying TWO token domains, so a decoder mistake here is
 * reachable from the storefront AND the dashboard. The two chains also fail
 * differently in a way nothing else in the project can show: the internal
 * decoder accepts two audiences by design (TASK-197's service audience) where
 * the customer decoder accepts one, so "wrong audience" is not one rule applied
 * twice.
 *
 * ---------------------------------------------------------------------------
 * WHY THESE TESTS EXIST AT ALL, WITH 252 ALREADY GREEN IN THIS MODULE.
 * ---------------------------------------------------------------------------
 * `CartTokenTest`'s comment states the shape and it holds here: almost every
 * test in this project authenticates with
 * `SecurityMockMvcRequestPostProcessors.jwt()`, **which installs an
 * already-authenticated token and never calls the decoder**. So the
 * authorization rules are covered and the decoder is not. `InternalOrderApiTest`
 * is the exception and goes furthest — it presents REAL signed tokens and proves
 * each chain refuses the other's — but every token it mints is well formed. A
 * decoder with its expiry validator removed, or its audience validator removed,
 * passes that entire class.
 *
 * Measured, not assumed. Deleting `new JwtAudienceValidator(...)` from
 * customerJwtDecoder and running the WHOLE module gives 272 tests, 1 failure —
 * and that one failure is `theDashboardAudienceIsRejectedOnTheCustomerChain`
 * below. The other 257 stay green, `InternalOrderApiTest` included.
 *
 * ---------------------------------------------------------------------------
 * HTTP, NOT THE DECODER — AND THAT IS A DEPARTURE FROM `CartTokenTest`.
 * ---------------------------------------------------------------------------
 * That class injects the `JwtDecoder` and asserts a `JwtException`. TASK-161's
 * expected result is that every negative case "returns the correct status and
 * leaks no data", and a `JwtException` is neither a status nor a response. A
 * request through the chain gives both — and it additionally proves the decoder
 * is WIRED to the chain, which a direct `decode(...)` call cannot: a chain built
 * with the wrong decoder bean would satisfy the decoder-level test on both sides
 * while answering every real request from one key.
 *
 * Each refusal is paired with a control that the SAME endpoint answers 200 for a
 * good token. Without it a 401 proves only that something failed, which is the
 * observability `InternalOrderApiTest` already records needing.
 */
@AutoConfigureMockMvc
@TestPropertySource(properties = {
    "spring.kafka.bootstrap-servers=localhost:1",
    "ministore.outbox.relay.enabled=false"
})
class OrderTokenTest extends AbstractIntegrationTest {

    private static final String CUSTOMER = "/api/v1/orders";
    private static final String INTERNAL = "/api/v1/internal/orders";

    private static final Instant VALID = Instant.now().plusSeconds(300);

    /** Five minutes past, well beyond JwtTimestampValidator's 60-second skew. */
    private static final Instant LONG_EXPIRED = Instant.now().minusSeconds(300);

    @Autowired private MockMvc mvc;

    /**
     * The decoders' own configuration, rather than the base class's constants.
     *
     * The constants are what the registry SETS; these records are what the
     * decoder was BUILT from. Reading them here means a token minted for a
     * negative case cannot drift from the thing refusing it — a wrong-audience
     * test whose "right" audience was also wrong would pass for the wrong reason
     * and keep passing after the audience check was deleted.
     */
    @Autowired private CustomerTokenProperties customerProperties;
    @Autowired private InternalTokenProperties internalProperties;

    // =====================================================================
    //  Controls — the endpoints answer a good token
    // =====================================================================

    @Test
    void aGoodCustomerTokenIsAccepted() throws Exception {
        mvc.perform(get(CUSTOMER).header("Authorization", bearer(customerToken(UUID.randomUUID()))))
            .andExpect(status().isOk());
    }

    @Test
    void aGoodInternalTokenIsAccepted() throws Exception {
        mvc.perform(get(INTERNAL)
                .header("Authorization", bearer(internalToken(UUID.randomUUID(), "order:read"))))
            .andExpect(status().isOk());
    }

    // =====================================================================
    //  Expired
    // =====================================================================

    @Test
    void anExpiredTokenIsRejectedOnTheCustomerChain() throws Exception {
        String token = mintToken(customerTokenKeyPair(), customerProperties.issuer(),
            customerProperties.audience(), LONG_EXPIRED);

        refused(CUSTOMER, token);
    }

    /**
     * THE INTERNAL CHAIN FAILS THIS ONE AS 403, NOT 200 — measured.
     *
     * Narrowing the validator to the issuer alone, so expiry stops being
     * checked, does not make this request succeed: the token decodes, carries
     * typ=access with no `perms`, and @PreAuthorize refuses it. So a test
     * asserting merely "not 200" would call a dropped expiry validator a pass on
     * this chain while catching it on the other. The status is asserted exactly
     * for that reason.
     */
    @Test
    void anExpiredTokenIsRejectedOnTheInternalChain() throws Exception {
        String token = mintToken(internalTokenKeyPair(), internalProperties.issuer(),
            internalProperties.audience(), LONG_EXPIRED);

        refused(INTERNAL, token);
    }

    // =====================================================================
    //  Tampered signature
    // =====================================================================

    @Test
    void aTamperedSignatureIsRejectedOnTheCustomerChain() throws Exception {
        refused(CUSTOMER, tamper(customerToken(UUID.randomUUID())));
    }

    @Test
    void aTamperedSignatureIsRejectedOnTheInternalChain() throws Exception {
        refused(INTERNAL, tamper(internalToken(UUID.randomUUID(), "order:read")));
    }

    // =====================================================================
    //  Wrong audience — and the internal chain's two legitimate ones
    // =====================================================================

    /** The dashboard's audience, presented to the storefront chain. */
    @Test
    void theDashboardAudienceIsRejectedOnTheCustomerChain() throws Exception {
        String token = mintToken(customerTokenKeyPair(), customerProperties.issuer(),
            internalProperties.audience(), VALID);

        refused(CUSTOMER, token);
    }

    /**
     * And the storefront's audience, presented to the internal chain.
     *
     * Signed by the INTERNAL key on purpose. A customer token would fail at the
     * signature and prove nothing about the audience check — which is the whole
     * difference between this and `InternalOrderApiTest`'s chain-separation
     * tests.
     */
    @Test
    void theStorefrontAudienceIsRejectedOnTheInternalChain() throws Exception {
        String token = mintToken(internalTokenKeyPair(), internalProperties.issuer(),
            customerProperties.audience(), VALID);

        refused(INTERNAL, token);
    }

    /**
     * THE SERVICE AUDIENCE IS ACCEPTED HERE, AND 403 IS THE EVIDENCE.
     *
     * `AnyAudienceValidator(audience, serviceAudience)` admits two audiences on
     * this chain deliberately — TASK-197, for saga participants holding service
     * tokens rather than a human's. So this is the one audience that must NOT be
     * refused, and the test pins the difference the only way it is visible: the
     * token decodes, carries typ=access with no `perms`, and is therefore
     * refused by @PreAuthorize instead.
     *
     * 401 here would mean the second audience had been dropped; 200 would mean
     * authority mapping had stopped working. Asserting 403 is what makes the
     * three outcomes distinguishable, and it is why this test is not simply
     * "service audience works".
     */
    @Test
    void theServiceAudienceDecodesAndIsThenRefusedForLackOfPermissions() throws Exception {
        String token = mintToken(internalTokenKeyPair(), internalProperties.issuer(),
            internalProperties.serviceAudience(), VALID);

        mvc.perform(get(INTERNAL).header("Authorization", bearer(token)))
            .andExpect(status().isForbidden());
    }

    // =====================================================================
    //  Wrong issuer
    // =====================================================================

    @Test
    void anotherIssuerIsRejectedOnTheCustomerChain() throws Exception {
        String token = mintToken(customerTokenKeyPair(), "https://auth.elsewhere.invalid/customer",
            customerProperties.audience(), VALID);

        refused(CUSTOMER, token);
    }

    /**
     * The internal issuer's own key, with the customer issuer's name.
     *
     * Worth its own case because the two issuer strings differ only in their
     * last path segment — `/customer` against `/internal` — so a decoder
     * configured from the wrong property would still be validating against a
     * plausible-looking value.
     */
    @Test
    void anotherIssuerIsRejectedOnTheInternalChain() throws Exception {
        String token = mintToken(internalTokenKeyPair(), customerProperties.issuer(),
            internalProperties.audience(), VALID);

        refused(INTERNAL, token);
    }

    // =====================================================================
    //  A key neither chain trusts
    // =====================================================================

    @Test
    void aForeignKeyIsRejectedOnTheCustomerChain() throws Exception {
        String token = mintToken(foreignKeyPair(), customerProperties.issuer(),
            customerProperties.audience(), VALID);

        refused(CUSTOMER, token);
    }

    @Test
    void aForeignKeyIsRejectedOnTheInternalChain() throws Exception {
        String token = mintToken(foreignKeyPair(), internalProperties.issuer(),
            internalProperties.audience(), VALID);

        refused(INTERNAL, token);
    }

    // =====================================================================
    //  Not a token at all
    // =====================================================================

    @Test
    void aMalformedTokenIsRejectedOnBothChains() throws Exception {
        refused(CUSTOMER, "not.a.jwt");
        refused(INTERNAL, "not.a.jwt");
    }

    /**
     * No Authorization header at all.
     *
     * The missing-token case is covered per service by the skeleton tests, but
     * it belongs beside these: it is the only one of the six that reaches the
     * entry point without the decoder running, so it is the case where a
     * challenge header could differ.
     */
    @Test
    void noTokenIsRejectedOnBothChains() throws Exception {
        leaksNothing(mvc.perform(get(CUSTOMER)).andExpect(status().isUnauthorized()).andReturn());
        leaksNothing(mvc.perform(get(INTERNAL)).andExpect(status().isUnauthorized()).andReturn());
    }

    // --- helpers ---

    /**
     * 401, nothing in the body, and a challenge that names no internal URL.
     *
     * The second half is the "leaks no data" clause of TASK-161's expected
     * result, asserted LIVE against the header a real refusal emits.
     * `BearerChallengeCoverageTest` asserts the wiring across all nine chains by
     * reading source; this asserts the output of two of them, and the pair is
     * deliberate — v11.63 records that the obvious alternative spelling,
     * `setResourceMetadataParameterResolver(request -> null)`, emits
     * `resource_metadata="null"`, which a source-level guard sees as sanitised
     * and a browser sees as a parameter.
     *
     * BOTH SHAPES MEASURED, by removing the entry point from both chains:
     *
     *   leaking:   Bearer error="invalid_token", error_description="...",
     *              error_uri="https://tools.ietf.org/html/rfc6750#section-3.1",
     *              resource_metadata="http://localhost/.well-known/oauth-protected-resource"
     *   sanitised: the same, without that last parameter
     *
     * Twelve of the fifteen tests here failed on it, the missing-token case
     * included — that one emits a bare `Bearer resource_metadata="..."` with no
     * error at all, which is why it is tested beside the decoder cases rather
     * than left to the skeleton test.
     *
     * NO ASSERTION ON THE SERVICE'S PORT, deliberately. The leaked URL is
     * `http://localhost/...` under MockMvc — the request carries no port — so a
     * `doesNotContain("8098")` clause could never fire and would read as
     * protection that is not there. `localhost` is the clause that catches the
     * host, and `error_uri`'s RFC link is the only other URL a legitimate
     * challenge carries.
     */
    private void refused(String path, String token) throws Exception {
        leaksNothing(mvc.perform(get(path).header("Authorization", bearer(token)))
            .andExpect(status().isUnauthorized())
            .andReturn());
    }

    private void leaksNothing(MvcResult result) {
        String challenge = result.getResponse().getHeader("WWW-Authenticate");

        assertThat(challenge)
            .as("a 401 must carry a Bearer challenge; without one the client cannot "
                + "tell an expired token from a missing permission")
            .isNotNull()
            .startsWith("Bearer");

        assertThat(challenge)
            .as("""
                the challenge names an internal URL. Spring Security 7 appends \
                resource_metadata="http://<this service>/.well-known/..." and the \
                gateway rewrites Host to the downstream service, so an ordinary \
                401 teaches the browser the internal topology - see v11.63 and \
                BearerChallenge.withoutResourceMetadata(). Actual: %s""", challenge)
            .doesNotContain("resource_metadata")
            .doesNotContain(".well-known")
            .doesNotContain("localhost");

        assertThat(result.getResponse().getContentAsByteArray())
            .as("""
                a security refusal must not carry a body. v11.31 measured this \
                live: Spring Security's own 401 is headers only, and the client's \
                refresh path keys on exactly that to tell it apart from an \
                application 401 such as INVALID_CREDENTIALS. A body here would \
                change that contract.""")
            .isEmpty();
    }

    private static KeyPair foreignKeyPair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }

    /**
     * Flips the FIRST signature character, not the last.
     *
     * TASK-198's lesson, repeated here rather than shared: the last base64url
     * character of a 256-byte signature carries only two significant bits, so
     * 'A' -> 'B' changes padding and the token still verifies.
     */
    private static String tamper(String token) {
        int signature = token.lastIndexOf('.') + 1;
        char first = token.charAt(signature);
        return token.substring(0, signature)
            + (first == 'A' ? 'B' : 'A')
            + token.substring(signature + 1);
    }

    private static String bearer(String token) {
        return "Bearer " + token;
    }
}
