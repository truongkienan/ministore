package com.ministore.internalidentity;

import com.ministore.internalidentity.config.AuthProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The security chain, exercised with hand-minted tokens.
 *
 * No fixtures: authorities come from the perms claim via JwtAuthenticationConverter,
 * not from the database, so a token with a random subject is enough to test every
 * accept and reject path.
 */
@AutoConfigureMockMvc
class InternalSecurityTest extends AbstractIntegrationTest {

    private static final String PROTECTED_ENDPOINT = "/api/v1/internal/roles";

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtEncoder jwtEncoder;
    @Autowired private AuthProperties properties;

    @Test
    void aMissingTokenIsRejected() throws Exception {
        mockMvc.perform(get(PROTECTED_ENDPOINT))
            .andExpect(status().isUnauthorized());
    }

    @Test
    void aMalformedTokenIsRejected() throws Exception {
        mockMvc.perform(get(PROTECTED_ENDPOINT).header(HttpHeaders.AUTHORIZATION, "Bearer not.a.jwt"))
            .andExpect(status().isUnauthorized());
    }

    @Test
    void aTamperedSignatureIsRejected() throws Exception {
        String tampered = tamper(accessToken("role:read"));

        mockMvc.perform(bearer(tampered))
            .andExpect(status().isUnauthorized());
    }

    @Test
    void anExpiredTokenIsRejected() throws Exception {
        // Five minutes past, well beyond the validator's 60-second clock skew.
        String expired = mint(properties.issuer(), properties.audience(), "access",
            Instant.now().minusSeconds(300), List.of("role:read"));

        mockMvc.perform(bearer(expired))
            .andExpect(status().isUnauthorized());
    }

    @Test
    void aTokenForAnotherAudienceIsRejected() throws Exception {
        String storefront = mint(properties.issuer(), "ministore-storefront", "access",
            Instant.now().plusSeconds(900), List.of("role:read"));

        mockMvc.perform(bearer(storefront))
            .andExpect(status().isUnauthorized());
    }

    @Test
    void aTokenFromAnotherIssuerIsRejected() throws Exception {
        String foreign = mint("https://auth.elsewhere.invalid/internal", properties.audience(),
            "access", Instant.now().plusSeconds(900), List.of("role:read"));

        mockMvc.perform(bearer(foreign))
            .andExpect(status().isUnauthorized());
    }

    @Test
    void aValidTokenCarryingThePermissionSucceeds() throws Exception {
        mockMvc.perform(bearer(accessToken("role:read")))
            .andExpect(status().isOk());
    }

    @Test
    void aValidTokenWithoutThePermissionIsForbidden() throws Exception {
        // Authenticates fine; simply lacks role:read. 403, not 401 — the
        // distinction TASK-046 turns on.
        mockMvc.perform(bearer(accessToken("order:read", "customer:read")))
            .andExpect(status().isForbidden());
    }

    @Test
    void aTokenWithNoPermissionsAtAllIsForbidden() throws Exception {
        mockMvc.perform(bearer(accessToken()))
            .andExpect(status().isForbidden());
    }

    /**
     * A password-change token is signed by the same key and passes issuer and
     * audience, so it authenticates. The converter grants it no authorities
     * because its typ is not "access" — which is what lets one JwtDecoder serve
     * both the filter chain and PasswordChangeService.
     */
    @Test
    void aPasswordChangeTokenGrantsNoAuthorities() throws Exception {
        String changeToken = mint(properties.issuer(), properties.audience(), "password_change",
            Instant.now().plusSeconds(300), List.of("role:read"));

        mockMvc.perform(bearer(changeToken))
            .andExpect(status().isForbidden());
    }

    @Test
    void theActuatorStaysOpen() throws Exception {
        mockMvc.perform(get("/actuator/health"))
            .andExpect(status().isOk());
    }

    // --- helpers ---

    private org.springframework.test.web.servlet.RequestBuilder bearer(String token) {
        return get(PROTECTED_ENDPOINT).header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
    }

    private String accessToken(String... perms) {
        return mint(properties.issuer(), properties.audience(), "access",
            Instant.now().plusSeconds(900), List.of(perms));
    }

    private String mint(String issuer, String audience, String typ,
                        Instant expiresAt, List<String> perms) {
        Instant now = Instant.now();

        // NimbusJwtEncoder asserts expiresAt is after issuedAt, so an expired
        // token has to be backdated rather than simply given a past expiry.
        Instant issuedAt = expiresAt.isBefore(now) ? expiresAt.minusSeconds(60) : now.minusSeconds(30);

        JwtClaimsSet claims = JwtClaimsSet.builder()
            .issuer(issuer)
            .audience(List.of(audience))
            .subject(UUID.randomUUID().toString())
            .issuedAt(issuedAt)
            .expiresAt(expiresAt)
            .id(UUID.randomUUID().toString())
            .claim("typ", typ)
            .claim("username", "security.test")
            .claim("roles", List.of("TEST_ROLE"))
            .claim("perms", perms)
            .build();

        return jwtEncoder.encode(JwtEncoderParameters.from(claims)).getTokenValue();
    }

    /**
     * Flips the FIRST signature character, not the last.
     *
     * The last base64url char of a 256-byte signature carries only 2 significant
     * bits — 256 mod 3 == 1, so the final group encodes one byte across two
     * chars. 'A' and 'B' differ solely in the four bits that must be zero, so
     * 'A' -> 'B' decodes to identical bytes and the token still verifies. That
     * made this test pass or fail on the generated key, at a 1-in-4 failure rate.
     * The first char's six bits are all significant.
     */
    private static String tamper(String token) {
        int signature = token.lastIndexOf('.') + 1;
        char first = token.charAt(signature);
        char replacement = (first == 'A') ? 'B' : 'A';
        return token.substring(0, signature) + replacement + token.substring(signature + 1);
    }
}
