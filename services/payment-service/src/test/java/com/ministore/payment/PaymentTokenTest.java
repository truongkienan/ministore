package com.ministore.payment;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * payment-service's decoder refuses a bad token — TASK-161.
 *
 * ---------------------------------------------------------------------------
 * THIS MODULE HAD NEVER SIGNED A TOKEN, AND ITS OWN HARNESS SAID SO.
 * ---------------------------------------------------------------------------
 * `AbstractIntegrationTest` discarded the private half the moment the public
 * PEM was written, under a comment explaining that it was fine: "the tests sign
 * nothing — `PayPalApiTest` uses `jwt()`, which bypasses the decoder entirely —
 * so this exists to let the context start, not to validate a token." Accurate,
 * and precisely the gap: `jwt()` installs an already-authenticated token, so
 * the rest of this module cannot tell a working signature check from an absent
 * one. order-service's base class carries the same correction from TASK-096 in
 * stronger terms.
 *
 * Measured: deleting `new JwtAudienceValidator(...)` from `customerJwtDecoder`
 * and running the whole module gives **111 tests, 2 failures** — both of them
 * the audience cases below. **The other 103 stay green.** The two failures come
 * back as 404 rather than 200, which is this class's own control status: the
 * token decoded, and the order simply is not there.
 *
 * So all six modes are here: expired, tampered, wrong audience, wrong issuer, a
 * key this service does not trust, and not-a-token.
 *
 * ---------------------------------------------------------------------------
 * WHY THE CONTROL EXPECTS 404, AND WHY THAT IS BETTER THAN A 200.
 * ---------------------------------------------------------------------------
 * The only authenticated endpoints here are `POST /{orderId}/paypal` and its
 * `/capture`, and a successful one calls PayPal. Capturing an order that does
 * not exist answers **404** — v11.79's deliberate shape, because a 403 would
 * confirm the order exists and turn the endpoint into a way to enumerate other
 * people's orders — and it never reaches PayPal.
 *
 * A 404 is therefore a stronger control than a 200 would be: it proves the
 * token was decoded AND that the ownership check ran, which is the one rule
 * `SecurityConfig` cannot express here because a customer token carries no
 * roles.
 *
 * The webhook at `/api/v1/payments/paypal/webhook` is this service's only
 * unauthenticated path and is deliberately out of scope — v11.80: it is matched
 * exactly, so nothing added later under `/paypal/` inherits the exception, and
 * `PayPalWebhookApiTest` owns it.
 */
@AutoConfigureMockMvc
class PaymentTokenTest extends AbstractIntegrationTest {

    @Autowired private MockMvc mvc;

    /**
     * The control: a genuinely signed token, decoded, and then 404 because the
     * order is nobody's. The first real token this module has ever presented.
     */
    @Test
    void aGoodCustomerTokenIsDecodedAndTheOrderIsSimplyNotFound() throws Exception {
        String token = mintToken(customerTokenKeyPair(), CUSTOMER_ISSUER,
            CUSTOMER_AUDIENCE, valid());

        mvc.perform(capture().header("Authorization", bearer(token)))
            .andExpect(status().isNotFound());
    }

    @Test
    void anExpiredTokenIsRejected() throws Exception {
        // Five minutes past, well beyond JwtTimestampValidator's 60-second skew.
        refused(mintToken(customerTokenKeyPair(), CUSTOMER_ISSUER, CUSTOMER_AUDIENCE,
            Instant.now().minusSeconds(300)));
    }

    @Test
    void aTamperedSignatureIsRejected() throws Exception {
        refused(tamper(mintToken(customerTokenKeyPair(), CUSTOMER_ISSUER,
            CUSTOMER_AUDIENCE, valid())));
    }

    /**
     * The dashboard audience, signed by the key this service DOES trust.
     *
     * Signed by the trusted key on purpose: an internal token would fail at the
     * signature and prove nothing about the audience check. This service serves
     * one account domain, so there is no legitimate second audience — unlike
     * catalog, inventory and order, where `AnyAudienceValidator` admits a
     * service token.
     */
    @Test
    void theDashboardAudienceIsRejected() throws Exception {
        refused(mintToken(customerTokenKeyPair(), CUSTOMER_ISSUER,
            "ministore-dashboard", valid()));
    }

    @Test
    void theServiceAudienceIsRejected() throws Exception {
        // ministore-internal is for machine callers. Nothing here answers to one:
        // every endpoint is a shopper paying for their own order.
        refused(mintToken(customerTokenKeyPair(), CUSTOMER_ISSUER,
            "ministore-internal", valid()));
    }

    @Test
    void anotherIssuerIsRejected() throws Exception {
        refused(mintToken(customerTokenKeyPair(), "https://auth.elsewhere.invalid/customer",
            CUSTOMER_AUDIENCE, valid()));
    }

    @Test
    void aTokenSignedByAnotherKeyIsRejected() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair foreign = generator.generateKeyPair();

        refused(mintToken(foreign, CUSTOMER_ISSUER, CUSTOMER_AUDIENCE, valid()));
    }

    @Test
    void aMalformedTokenIsRejected() throws Exception {
        refused("not.a.jwt");
    }

    // --- helpers ---

    private static Instant valid() {
        return Instant.now().plusSeconds(600);
    }

    /**
     * An order id that exists nowhere, so the control cannot reach PayPal.
     *
     * The capture path rather than the create path: create takes a JSON body
     * with return and cancel URLs, and a 400 from bean validation would arrive
     * before the 404 and tell us nothing about the token.
     */
    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
        capture() {
        return post("/api/v1/payments/{id}/paypal/capture", UUID.randomUUID());
    }

    /**
     * 401, an empty body, and a challenge naming no internal URL — TASK-161's
     * "leaks no data" clause, asserted live rather than from source.
     * `BearerChallengeCoverageTest` checks the wiring across all nine chains;
     * this checks what one of them emits, and v11.63 records why both are
     * wanted. No clause on this service's port: under MockMvc the host carries
     * none, so one could never fire.
     */
    private void refused(String token) throws Exception {
        MvcResult result = mvc.perform(capture().header("Authorization", bearer(token)))
            .andExpect(status().isUnauthorized())
            .andReturn();

        String challenge = result.getResponse().getHeader("WWW-Authenticate");

        assertThat(challenge).as("a 401 must carry a Bearer challenge").isNotNull()
            .startsWith("Bearer");
        assertThat(challenge)
            .as("the challenge names an internal URL - see v11.63 and "
                + "BearerChallenge.withoutResourceMetadata(). Actual: %s", challenge)
            .doesNotContain("resource_metadata")
            .doesNotContain(".well-known")
            .doesNotContain("localhost");
        assertThat(result.getResponse().getContentAsByteArray())
            .as("a security refusal must not carry a body; v11.31 measured "
                + "Spring Security's own 401 as headers only")
            .isEmpty();
    }

    /**
     * Flips the FIRST signature character, not the last — TASK-198's lesson:
     * the last base64url character of a 256-byte signature carries only two
     * significant bits, so changing it alters padding and the token still
     * verifies. Repeated per service because `common` publishes no test-jar.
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
