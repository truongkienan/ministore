package com.ministore.catalog;

import com.ministore.catalog.config.InternalTokenProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * catalog-service's decoder refuses a bad token — TASK-161.
 *
 * ---------------------------------------------------------------------------
 * WHAT WAS ALREADY COVERED, AND WHY THIS CLASS IS SHORTER THAN order-service's.
 * ---------------------------------------------------------------------------
 * `InternalTokenAudienceTest` (TASK-197 Stage 2) already proves the two
 * audience cases and the wrong-issuer case at the decoder, and it is left alone:
 * the audience validator is what that task changed, and the test belongs beside
 * it. Re-asserting them here would be a second place to update.
 *
 * What nothing covered is the other four modes — **expired, tampered signature,
 * a key this service does not trust, and not-a-token** — plus the status and the
 * challenge header, since `InternalTokenAudienceTest` calls `decode(...)` and
 * never makes a request.
 *
 * ---------------------------------------------------------------------------
 * OVER HTTP, FOR THE REASON `OrderTokenTest` RECORDS.
 * ---------------------------------------------------------------------------
 * TASK-161's expected result is that every negative case "returns the correct
 * status and leaks no data", and a `JwtException` is neither. A request also
 * proves the decoder is wired to the chain, which a direct `decode(...)` call
 * cannot see.
 *
 * `/api/v1/admin/units` is the endpoint because it is the cheapest authenticated
 * one — TASK-142's four seeded unit codes, no fixtures, `product:read`. The
 * public paths would answer 200 to anything: `/actuator/**`, `/media/**` and
 * `/api/v1/shop/**` are all `permitAll()` here, which is the deliberate
 * arrangement v11.21 records for an `<img>` that cannot send a header.
 */
@AutoConfigureMockMvc
class CatalogTokenTest extends AbstractIntegrationTest {

    private static final String ADMIN = "/api/v1/admin/units";

    @Autowired private MockMvc mvc;
    @Autowired private InternalTokenProperties properties;

    private JwtEncoder trusted;

    @BeforeEach
    void buildEncoderFromTheTrustedKeyPair() {
        trusted = NimbusJwtEncoder.withKeyPair(testPublicKey(), testPrivateKey()).build();
    }

    /**
     * The control. Without it every refusal below proves only that something
     * failed — the endpoint could be missing, or the seed absent.
     */
    @Test
    void aGoodDashboardTokenIsAccepted() throws Exception {
        mvc.perform(get(ADMIN).header("Authorization", bearer(mint(trusted, valid()))))
            .andExpect(status().isOk());
    }

    @Test
    void anExpiredTokenIsRejected() throws Exception {
        // Five minutes past, well beyond JwtTimestampValidator's 60-second skew.
        refused(mint(trusted, Instant.now().minusSeconds(300)));
    }

    @Test
    void aTamperedSignatureIsRejected() throws Exception {
        refused(tamper(mint(trusted, valid())));
    }

    /**
     * A key this service does not hold.
     *
     * The storefront's key would do as well and would say something narrower;
     * a freshly generated pair says the general thing, which is that the
     * signature is checked at all rather than that one particular issuer is
     * excluded.
     */
    @Test
    void aTokenSignedByAnotherKeyIsRejected() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var foreign = generator.generateKeyPair();

        JwtEncoder other = NimbusJwtEncoder.withKeyPair(
            (RSAPublicKey) foreign.getPublic(),
            (RSAPrivateKey) foreign.getPrivate()).build();

        refused(mint(other, valid()));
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
     * 401, an empty body, and a challenge naming no internal URL.
     *
     * The last is TASK-161's "leaks no data" clause, asserted live rather than
     * from source: `BearerChallengeCoverageTest` checks that every chain is
     * passed `BearerChallenge.withoutResourceMetadata()`, and this checks what
     * one of them actually emits. v11.63 records why both are wanted — the
     * obvious alternative spelling emits `resource_metadata="null"`, which reads
     * as sanitised in source and as a parameter in a browser.
     *
     * No clause on this service's port: under MockMvc the host is `localhost`
     * with no port at all, so one could never fire. Measured on order-service.
     */
    private void refused(String token) throws Exception {
        MvcResult result = mvc.perform(get(ADMIN).header("Authorization", bearer(token)))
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

    private String mint(JwtEncoder encoder, Instant expiresAt) {
        Instant now = Instant.now();

        // NimbusJwtEncoder asserts expiresAt is after issuedAt, so an expired
        // token has to be backdated rather than simply given a past expiry.
        Instant issuedAt = expiresAt.isBefore(now) ? expiresAt.minusSeconds(60) : now;

        JwtClaimsSet claims = JwtClaimsSet.builder()
            .issuer(properties.issuer())
            .audience(List.of(properties.audience()))
            .subject("00000000-0000-0000-0000-000000000001")
            .issuedAt(issuedAt)
            .expiresAt(expiresAt)
            .claim("typ", "access")
            .claim("username", "admin")
            .claim("perms", List.of("product:read"))
            .build();

        return encoder.encode(JwtEncoderParameters.from(claims)).getTokenValue();
    }

    /**
     * Flips the FIRST signature character, not the last — TASK-198's lesson:
     * the last base64url character of a 256-byte signature carries only two
     * significant bits, so changing it alters padding and the token still
     * verifies. Repeated per service rather than shared, because `common`
     * publishes no test-jar.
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
