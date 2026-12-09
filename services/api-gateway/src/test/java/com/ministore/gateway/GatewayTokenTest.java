package com.ministore.gateway;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The gateway's own decoder refuses a bad token — TASK-161, and the last of the
 * nine chains.
 *
 * ---------------------------------------------------------------------------
 * THE "DESIGN QUESTION" WAS ANSWERED BY THE CODE, AND I HAD IT BACKWARDS.
 * ---------------------------------------------------------------------------
 * `TokenFailureCoverageTest` listed api-gateway last and said why: it "decodes
 * in order to route, and what a bad token should do there may be *pass it
 * through and let the service refuse*, which is a design question rather than a
 * missing test."
 *
 * Reading `SecurityConfig` settles it, and its class comment had said so since
 * TASK-007: **"The internal API is verified here and again in
 * internal-identity-service. The duplication is deliberate: a call arriving
 * directly on 8092, bypassing the gateway, must still fail. Network position is
 * not authentication."** The gateway refuses, the service refuses again, and
 * neither relies on the other. So this is an ordinary chain owing an ordinary
 * test — the hypothesis was reasonable and wrong, which is why it was written
 * down rather than acted on.
 *
 * ---------------------------------------------------------------------------
 * BOTH HALVES OF THE SPLIT ARE ASSERTED, AND THE SECOND IS THE INTERESTING ONE.
 * ---------------------------------------------------------------------------
 * `internalApiChain` matches `/api/v1/internal/**` and `/api/v1/admin/**`.
 * `openChain` permits everything else — the storefront, the auth endpoints that
 * are how a token is obtained, and actuator.
 *
 * **The gateway holds ONE decoder, the internal issuer's.** There is no
 * `customerJwtDecoder` here and no customer key. So if that matcher were ever
 * widened — to `/**`, or to a prefix that happened to swallow the customer
 * paths — the gateway would 401 every storefront request at the edge with the
 * correct customer token in hand, because it cannot verify a signature it has
 * no key for. `aBadTokenOnACustomerPathIsNotRefusedHere` is what fails if that
 * happens, and nothing else in the project could see it: `RouteCoverageTest`
 * reads the route yaml, not the filter chains.
 *
 * ---------------------------------------------------------------------------
 * NO CONTAINER, AND IT NEEDS THREE PROPERTIES.
 * ---------------------------------------------------------------------------
 * The gateway owns no datastore, so this is the cheapest `@SpringBootTest` in
 * the project. Every downstream URI in its yaml carries a localhost default;
 * the only undefaulted properties are the three internal-token ones, generated
 * here for the reason `AbstractIntegrationTest` records elsewhere — `.gitignore`
 * excludes `*.pem`, so a committed test key would be absent in CI.
 */
@SpringBootTest
@AutoConfigureMockMvc
@DisplayName("the gateway's decoder refuses a bad token")
class GatewayTokenTest {

    /** Guarded by internalApiChain. The route exists; the backend does not. */
    private static final String INTERNAL = "/api/v1/internal/users";

    /** Permitted by openChain, and routed to order-service. */
    private static final String CUSTOMER = "/api/v1/orders";

    private static final String ISSUER = "https://auth.test.local/internal";
    private static final String AUDIENCE = "ministore-dashboard-test";

    private static KeyPair keyPair;
    private static Path publicKeyPath;

    @DynamicPropertySource
    static synchronized void internalToken(DynamicPropertyRegistry registry) {
        if (publicKeyPath == null) {
            try {
                KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
                generator.initialize(2048);
                keyPair = generator.generateKeyPair();
                publicKeyPath = writePublicKeyPem(keyPair);
            } catch (Exception e) {
                throw new IllegalStateException("could not generate a test key pair", e);
            }
        }
        registry.add("ministore.internal-token.issuer", () -> ISSUER);
        registry.add("ministore.internal-token.audience", () -> AUDIENCE);
        registry.add("ministore.internal-token.public-key-path", () -> publicKeyPath.toString());

        /*
         * EVERY DOWNSTREAM URI GOES TO PORT 1, AND THIS CLASS IS WRONG WITHOUT IT.
         *
         * The yaml defaults each to a real localhost port, so with the
         * development stack up a request that gets past the filter chain is
         * PROXIED for real - and internal-identity-service would then decode the
         * token with ITS key, not the one generated here, and answer 401. The
         * control below asserts "not 401", so it would pass in CI, where nothing
         * is listening, and fail on a developer machine with the stack running.
         * The inverse of the hazard order-service's harness records in the same
         * words: "port 1, so an accidental real call fails immediately rather
         * than reaching a service that happens to be running on the developer's
         * machine and quietly making the test pass for the wrong reason."
         *
         * Nothing here wants a downstream. Every assertion is about whether the
         * GATEWAY refused, so the only thing a reachable service can do is make
         * the answer depend on which machine ran it - v11.60's lesson, where five
         * clean local runs said nothing about CI.
         */
        for (String service : List.of("CUSTOMER_AUTH", "INTERNAL_IDENTITY", "ADDRESS",
            "CATALOG", "INVENTORY", "CUSTOMER", "CART", "ORDER", "PAYMENT", "NOTIFICATION")) {
            registry.add(service + "_URI", () -> "http://localhost:1");
        }
    }

    @Autowired private MockMvc mvc;
    @Autowired private org.springframework.core.env.Environment environment;

    /**
     * THAT THE PORT-1 OVERRIDE ACTUALLY TOOK.
     *
     * Asserted on the RESOLVED value, not on the presence of the registration,
     * for the reason order-service's harness gives about its broker pin: a
     * property that looks registered and is not is invisible, and here it would
     * be invisible in CI specifically - nothing listens on 8092 there, so every
     * test would pass whether the override worked or not, and the class would
     * start failing the first time someone ran it with the stack up.
     *
     * One name per placeholder in the gateway's yaml; a renamed placeholder
     * silently falls back to its localhost default, which is the shape v11.34
     * records for a misspelled property reading healthy in a resolved route
     * table.
     */
    @org.junit.jupiter.api.BeforeEach
    void noDownstreamIsReachable() {
        for (String service : List.of("CUSTOMER_AUTH", "INTERNAL_IDENTITY", "ADDRESS",
            "CATALOG", "INVENTORY", "CUSTOMER", "CART", "ORDER", "PAYMENT", "NOTIFICATION")) {

            assertThat(environment.getProperty(service + "_URI"))
                .as("%s_URI did not resolve to the unreachable port. The gateway "
                        + "would PROXY a request that gets past the filter chain, and "
                        + "the downstream service would decode the token with its own "
                        + "key and answer 401 - making this class pass in CI and fail "
                        + "wherever the development stack is up.", service)
                .isEqualTo("http://localhost:1");
        }
    }

    // =====================================================================
    //  The guarded chain
    // =====================================================================

    /**
     * THE CONTROL, AND ITS STATUS IS THE EVIDENCE.
     *
     * A good token gets past the filter chain into routing, which then tries to
     * reach internal-identity-service on localhost:8092 and cannot — nothing is
     * running. So the assertion is that the refusal is NOT 401: anything else
     * means the token was accepted and the request reached the router, which is
     * exactly what the negative cases below must be measured against.
     *
     * Deliberately not pinned to an exact upstream-failure status. That status
     * belongs to Spring Cloud Gateway's error handling, is nothing this task
     * decided, and pinning it would make this test fail on an upgrade for a
     * reason unrelated to tokens.
     */
    @Test
    void aGoodInternalTokenGetsPastSecurityAndIntoRouting() throws Exception {
        MvcResult result = mvc.perform(get(INTERNAL)
                .header("Authorization", bearer(mint(keyPair, ISSUER, AUDIENCE, valid()))))
            .andReturn();

        assertThat(result.getResponse().getStatus())
            .as("a good token must get past the gateway's filter chain; 401 here "
                + "means the decoder rejected a token it was configured to accept")
            .isNotEqualTo(401);
    }

    @Test
    void anExpiredTokenIsRejected() throws Exception {
        // Five minutes past, well beyond JwtTimestampValidator's 60-second skew.
        refused(mint(keyPair, ISSUER, AUDIENCE, Instant.now().minusSeconds(300)));
    }

    @Test
    void aTamperedSignatureIsRejected() throws Exception {
        refused(tamper(mint(keyPair, ISSUER, AUDIENCE, valid())));
    }

    /**
     * The storefront audience, signed by the key the gateway DOES trust.
     *
     * Signed by the trusted key on purpose: a real customer token would fail at
     * the signature and prove nothing about the audience check.
     */
    @Test
    void theStorefrontAudienceIsRejected() throws Exception {
        refused(mint(keyPair, ISSUER, "ministore-client", valid()));
    }

    @Test
    void anotherIssuerIsRejected() throws Exception {
        refused(mint(keyPair, "https://auth.elsewhere.invalid/internal", AUDIENCE, valid()));
    }

    @Test
    void aTokenSignedByAnotherKeyIsRejected() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);

        refused(mint(generator.generateKeyPair(), ISSUER, AUDIENCE, valid()));
    }

    @Test
    void aMalformedTokenIsRejected() throws Exception {
        refused("not.a.jwt");
    }

    @Test
    void noTokenIsRejected() throws Exception {
        leaksNothing(mvc.perform(get(INTERNAL))
            .andExpect(status().isUnauthorized())
            .andReturn());
    }

    // =====================================================================
    //  The open chain — the half that must NOT be guarded here
    // =====================================================================

    /**
     * A BAD TOKEN ON A CUSTOMER PATH IS NOT THE GATEWAY'S TO REFUSE.
     *
     * The gateway holds only the internal issuer's key, so it could not verify
     * a customer token even if it tried. `openChain` permits these paths and the
     * token travels on; order-service's `customerChain` is what refuses it, and
     * `OrderTokenTest` proves that it does.
     *
     * This asserts the arrangement rather than an outcome, and it is the one
     * assertion here that guards against a plausible mistake: widening
     * `internalApiChain`'s `securityMatcher` would 401 every storefront request
     * at the edge, with a perfectly good token, for a signature the gateway
     * cannot check. `RouteCoverageTest` reads the route yaml and cannot see it.
     */
    @Test
    void aBadTokenOnACustomerPathIsNotRefusedHere() throws Exception {
        MvcResult result = mvc.perform(get(CUSTOMER)
                .header("Authorization", bearer("not.a.jwt")))
            .andReturn();

        assertThat(result.getResponse().getStatus())
            .as("""
                The gateway refused a customer-path request. It holds ONLY the \
                internal issuer's key, so if internalApiChain's securityMatcher \
                has been widened to cover this path, the gateway now 401s every \
                storefront request - including ones carrying a valid customer \
                token - because it cannot verify a signature it has no key for. \
                Customer tokens are refused DOWNSTREAM; see OrderTokenTest.""")
            .isNotEqualTo(401);
    }

    /** And the same for an anonymous one, which is the storefront's normal state. */
    @Test
    void anAnonymousCustomerPathRequestIsNotRefusedHere() throws Exception {
        assertThat(mvc.perform(get(CUSTOMER)).andReturn().getResponse().getStatus())
            .as("most catalog and shop paths are public, so an anonymous request "
                + "through the gateway is normal and must reach the service")
            .isNotEqualTo(401);
    }

    // --- helpers ---

    private static Instant valid() {
        return Instant.now().plusSeconds(600);
    }

    /**
     * 401, an empty body, and a challenge naming no internal URL.
     *
     * THE GATEWAY IS WHERE THE LEAK MATTERED MOST, which is why this is asserted
     * here as well as in source by `BearerChallengeCoverageTest`: v11.63 records
     * that the gateway rewrites `Host` to the downstream service, so Spring
     * Security 7's `resource_metadata` parameter taught the browser an internal
     * service's address from an ordinary 401. This is the chain a browser
     * actually talks to.
     *
     * No clause on a port: under MockMvc the host carries none, measured on
     * order-service.
     */
    private void refused(String token) throws Exception {
        leaksNothing(mvc.perform(get(INTERNAL).header("Authorization", bearer(token)))
            .andExpect(status().isUnauthorized())
            .andReturn());
    }

    private void leaksNothing(MvcResult result) throws Exception {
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

    private static String mint(KeyPair pair, String issuer, String audience, Instant expiresAt)
        throws Exception {
        Instant now = Instant.now();
        Instant issuedAt = expiresAt.isBefore(now) ? expiresAt.minusSeconds(60) : now;

        JWTClaimsSet claims = new JWTClaimsSet.Builder()
            .subject(UUID.randomUUID().toString())
            .issuer(issuer)
            .audience(List.of(audience))
            .issueTime(Date.from(issuedAt))
            .expirationTime(Date.from(expiresAt))
            .jwtID(UUID.randomUUID().toString())
            .claim("typ", "access")
            .claim("perms", List.of("user:read"))
            .build();

        SignedJWT jwt = new SignedJWT(
            new JWSHeader.Builder(JWSAlgorithm.RS256).build(), claims);
        jwt.sign(new RSASSASigner(pair.getPrivate()));
        return jwt.serialize();
    }

    /**
     * Flips the FIRST signature character, not the last — TASK-198's lesson:
     * the last base64url character of a 256-byte signature carries only two
     * significant bits, so changing it alters padding and the token still
     * verifies.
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

    private static Path writePublicKeyPem(KeyPair pair) throws IOException {
        String body = Base64.getMimeEncoder(64, System.lineSeparator().getBytes())
            .encodeToString(pair.getPublic().getEncoded());

        String pem = "-----BEGIN PUBLIC KEY-----" + System.lineSeparator()
            + body + System.lineSeparator()
            + "-----END PUBLIC KEY-----" + System.lineSeparator();

        Path file = Files.createTempFile("gateway-test-public", ".pem");
        file.toFile().deleteOnExit();
        Files.writeString(file, pem);
        return file;
    }
}
