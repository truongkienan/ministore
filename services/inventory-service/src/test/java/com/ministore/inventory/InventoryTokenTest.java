package com.ministore.inventory;

import com.ministore.inventory.config.InternalTokenProperties;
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
 * inventory-service's decoder refuses a bad token — TASK-161.
 *
 * ---------------------------------------------------------------------------
 * NOTHING HERE WAS COVERED, UNLIKE catalog-service.
 * ---------------------------------------------------------------------------
 * Both services took TASK-197 Stage 2's `AnyAudienceValidator`, but only
 * catalog got `InternalTokenAudienceTest` with it — so inventory has run since
 * Phase 7 with no test of any token-failure mode, while `StockAdjustmentTest`
 * mints real signed tokens throughout and looks like it covers this. It proves
 * the PERMISSION rules (`inventory:read` against `order:read`, and an
 * unauthenticated caller), and every token it mints is well formed.
 *
 * That is the incidental-coverage shape TASK-109 and TASK-116 both found, and
 * the reason `TokenFailureCoverageTest` lists services rather than trusting a
 * module's test count.
 *
 * The full set is therefore here: expired, tampered, wrong audience, wrong
 * issuer, a key this service does not trust, and not-a-token — over HTTP, for
 * the reason `OrderTokenTest` records. `/api/v1/admin/stock/movements`
 * unfiltered is the endpoint: `inventory:read`, and no fixture needed.
 */
@AutoConfigureMockMvc
class InventoryTokenTest extends AbstractIntegrationTest {

    private static final String ADMIN = "/api/v1/admin/stock/movements";

    @Autowired private MockMvc mvc;
    @Autowired private InternalTokenProperties properties;

    private JwtEncoder trusted;

    @BeforeEach
    void buildEncoderFromTheTrustedKeyPair() {
        trusted = NimbusJwtEncoder.withKeyPair(testPublicKey(), testPrivateKey()).build();
    }

    /** The control, so each refusal below is attributable to the token. */
    @Test
    void aGoodDashboardTokenIsAccepted() throws Exception {
        mvc.perform(get(ADMIN).header("Authorization", bearer(mint(trusted,
                properties.issuer(), properties.audience(), valid(), "access"))))
            .andExpect(status().isOk());
    }

    @Test
    void anExpiredTokenIsRejected() throws Exception {
        // Five minutes past, well beyond JwtTimestampValidator's 60-second skew.
        refused(mint(trusted, properties.issuer(), properties.audience(),
            Instant.now().minusSeconds(300), "access"));
    }

    @Test
    void aTamperedSignatureIsRejected() throws Exception {
        refused(tamper(mint(trusted, properties.issuer(), properties.audience(),
            valid(), "access")));
    }

    /**
     * The storefront audience, signed by the internal key.
     *
     * Signed by the TRUSTED key on purpose: a customer token would fail at the
     * signature and prove nothing about the audience check. Accepting two
     * audiences must not mean accepting any.
     */
    @Test
    void theStorefrontAudienceIsRejected() throws Exception {
        refused(mint(trusted, properties.issuer(), "ministore-client", valid(), "access"));
    }

    /**
     * THE SERVICE AUDIENCE IS ACCEPTED, AND 403 IS THE EVIDENCE.
     *
     * `AnyAudienceValidator(audience, serviceAudience)` admits two audiences
     * deliberately — TASK-197 Stage 2, because cart-service calls this service
     * with a service token rather than a human's. So this is the one audience
     * that must NOT be refused, and the only way to see the difference is the
     * status: the token decodes, carries typ=service with no `scope`, and is
     * refused by @PreAuthorize instead.
     *
     * 401 here would mean the second audience had been dropped and TASK-197's
     * gRPC callers had silently broken; 200 would mean a scopeless service
     * token was granting authorities.
     */
    @Test
    void theServiceAudienceDecodesAndIsThenRefusedForLackOfScope() throws Exception {
        String token = mint(trusted, properties.issuer(), properties.serviceAudience(),
            valid(), "service");

        mvc.perform(get(ADMIN).header("Authorization", bearer(token)))
            .andExpect(status().isForbidden());
    }

    @Test
    void anotherIssuerIsRejected() throws Exception {
        refused(mint(trusted, "https://auth.elsewhere.invalid/internal",
            properties.audience(), valid(), "access"));
    }

    @Test
    void aTokenSignedByAnotherKeyIsRejected() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var foreign = generator.generateKeyPair();

        JwtEncoder other = NimbusJwtEncoder.withKeyPair(
            (RSAPublicKey) foreign.getPublic(),
            (RSAPrivateKey) foreign.getPrivate()).build();

        refused(mint(other, properties.issuer(), properties.audience(), valid(), "access"));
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
     * 401, an empty body, and a challenge naming no internal URL — TASK-161's
     * "leaks no data" clause, asserted live rather than from source.
     * `BearerChallengeCoverageTest` checks the wiring across all nine chains;
     * this checks what one of them emits, and v11.63 records why both are
     * wanted. No clause on this service's port: under MockMvc the host carries
     * none, so one could never fire.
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

    /**
     * typ decides which claim authorities come from and plays no part in
     * decoding — `access` reads `perms`, `service` reads `scope`, anything else
     * gets nothing. It is a parameter here only so the service-audience case can
     * be the kind of token that audience exists for.
     */
    private String mint(JwtEncoder encoder, String issuer, String audience,
                        Instant expiresAt, String typ) {
        Instant now = Instant.now();

        // NimbusJwtEncoder asserts expiresAt is after issuedAt, so an expired
        // token has to be backdated rather than simply given a past expiry.
        Instant issuedAt = expiresAt.isBefore(now) ? expiresAt.minusSeconds(60) : now;

        JwtClaimsSet.Builder claims = JwtClaimsSet.builder()
            .issuer(issuer)
            .audience(List.of(audience))
            .subject("00000000-0000-0000-0000-000000000001")
            .issuedAt(issuedAt)
            .expiresAt(expiresAt)
            .claim("typ", typ);

        if ("access".equals(typ)) {
            claims.claim("username", "admin").claim("perms", List.of("inventory:read"));
        }

        return encoder.encode(JwtEncoderParameters.from(claims.build())).getTokenValue();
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
