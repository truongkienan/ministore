package com.ministore.notification;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.mongodb.MongoDBContainer;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * notification-service's decoder refuses a bad token — TASK-161.
 *
 * ---------------------------------------------------------------------------
 * WHAT WAS ALREADY COVERED.
 * ---------------------------------------------------------------------------
 * `NotificationApiTest` covers the missing token, the wrong issuer and the
 * wrong audience, and it does it properly — with genuinely signed tokens from
 * `CustomerTokenFixture` rather than `jwt()`, for the reason that fixture's own
 * comment gives. Those three are left there.
 *
 * What nothing covered is **expired, tampered signature, a key this service
 * does not trust, and not-a-token**, plus the challenge header. The expiry case
 * needed a fixture change: `tokenFor` fixed 900 seconds, and a token signed by
 * another pair cannot stand in for an expired one because it fails at the
 * signature, so the expiry is never examined.
 *
 * ---------------------------------------------------------------------------
 * THE ONLY CHAIN HERE IS THE STOREFRONT'S, AND /me/ IS ALL OF IT.
 * ---------------------------------------------------------------------------
 * Every endpoint reads the customer from the token subject (v11.89 — `/me/` is
 * stronger than an ownership check because there is no id to substitute), so
 * the decoder is the ONLY thing between an anonymous request and someone's
 * notifications. There is no permission claim to fall back on and no second
 * audience: a token that decodes is authorized.
 */
@SpringBootTest
@AutoConfigureMockMvc
@DisplayName("the notification decoder refuses a bad token")
class NotificationTokenTest {

    private static final String BASE = "/api/v1/me/notifications";

    @ServiceConnection
    static final MongoDBContainer MONGO = new MongoDBContainer("mongo:8");

    static {
        MONGO.start();
    }

    @DynamicPropertySource
    static void customerToken(DynamicPropertyRegistry registry) {
        CustomerTokenFixture.register(registry);
    }

    @Autowired private MockMvc mvc;

    private final UUID me = UUID.randomUUID();

    /**
     * The control. Without it every refusal below proves only that something
     * failed, and an empty list is a perfectly good 200 here.
     */
    @Test
    void aGoodCustomerTokenIsAccepted() throws Exception {
        mvc.perform(get(BASE).header("Authorization",
                bearer(CustomerTokenFixture.tokenFor(me))))
            .andExpect(status().isOk());
    }

    @Test
    void anExpiredTokenIsRejected() throws Exception {
        // Five minutes past, well beyond JwtTimestampValidator's 60-second skew.
        refused(CustomerTokenFixture.tokenFor(me, CustomerTokenFixture.ISSUER,
            CustomerTokenFixture.AUDIENCE, Instant.now().minusSeconds(300)));
    }

    @Test
    void aTamperedSignatureIsRejected() throws Exception {
        refused(tamper(CustomerTokenFixture.tokenFor(me)));
    }

    @Test
    void aTokenSignedByAnotherKeyIsRejected() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair foreign = generator.generateKeyPair();

        // Right issuer, right audience, right shape — wrong key. The refusal
        // must come from the signature, which is what makes the storefront
        // issuer's key the thing this service actually depends on.
        refused(CustomerTokenFixture.tokenSignedBy(foreign, me));
    }

    @Test
    void aMalformedTokenIsRejected() throws Exception {
        refused("not.a.jwt");
    }

    // --- helpers ---

    /**
     * 401, an empty body, and a challenge naming no internal URL — TASK-161's
     * "leaks no data" clause, asserted live rather than from source.
     * `BearerChallengeCoverageTest` checks the wiring across all nine chains;
     * this checks what one of them emits, and v11.63 records why both are
     * wanted. No clause on this service's port: under MockMvc the host carries
     * none, so one could never fire.
     */
    private void refused(String token) throws Exception {
        MvcResult result = mvc.perform(get(BASE).header("Authorization", bearer(token)))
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
