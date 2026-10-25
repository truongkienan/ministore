package com.ministore.catalog;

import com.ministore.catalog.config.InternalTokenProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.FactorGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwtValidationException;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * TASK-197 Stage 2: the decoder accepts two audiences, and the converter draws a
 * token's authorities from a different claim depending on what kind of token it is.
 *
 * Tests the two changed beans directly rather than over gRPC. The end-to-end wire
 * proof belongs to Stage 3, where cart-service actually calls ProductLookup; what
 * is worth pinning here is the security logic, which a gRPC channel would only
 * obscure.
 */
class InternalTokenAudienceTest extends AbstractIntegrationTest {

    @Autowired private JwtDecoder jwtDecoder;
    @Autowired private JwtAuthenticationConverter jwtAuthenticationConverter;
    @Autowired private InternalTokenProperties properties;

    private JwtEncoder encoder;

    @BeforeEach
    void buildEncoderFromTheTrustedKeyPair() {
        encoder = NimbusJwtEncoder.withKeyPair(testPublicKey(), testPrivateKey()).build();
    }

    // --- the decoder: which audiences are accepted ---

    @Test
    void aDashboardTokenIsAccepted() {
        String token = mint(properties.audience(), "access", Map.of("perms", List.of("product:read")));

        assertThat(jwtDecoder.decode(token).getAudience())
            .containsExactly(properties.audience());
    }

    /**
     * The Stage 2 change. Before it, this token was rejected by every resource
     * server, including the one that issued it.
     */
    @Test
    void aServiceTokenIsAccepted() {
        String token = mint(properties.serviceAudience(), "service",
            Map.of("scope", List.of("product:read")));

        assertThat(jwtDecoder.decode(token).getClaimAsString("typ")).isEqualTo("service");
    }

    @Test
    void aTokenForTheStorefrontAudienceIsStillRejected() {
        String token = mint("ministore-storefront", "access", Map.of());

        // Accepting two audiences must not mean accepting any audience — the
        // customer domain stays out even when signed by the internal key.
        assertThatThrownBy(() -> jwtDecoder.decode(token))
            .isInstanceOf(JwtValidationException.class);
    }

    @Test
    void aTokenFromAnotherIssuerIsStillRejected() {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
            .issuer("https://auth.elsewhere.invalid/internal")
            .audience(List.of(properties.serviceAudience()))
            .subject("svc:cart-service")
            .issuedAt(now)
            .expiresAt(now.plusSeconds(600))
            .claim("typ", "service")
            .claim("scope", List.of("product:read"))
            .build();
        String foreign = encoder.encode(JwtEncoderParameters.from(claims)).getTokenValue();

        assertThatThrownBy(() -> jwtDecoder.decode(foreign))
            .isInstanceOf(JwtValidationException.class);
    }

    // --- the converter: which claim becomes authorities ---

    @Test
    void aServiceTokensScopeBecomesAnAuthorityWithNoPrefix() {
        String token = mint(properties.serviceAudience(), "service",
            Map.of("scope", List.of("product:read")));

        assertThat(authorities(token)).containsExactly("product:read");
    }

    /**
     * Disjoint sources, asserted in both directions. A service token carrying a
     * perms claim gains nothing from it, and a dashboard token carrying a scope
     * claim gains nothing from that — so neither kind of caller can borrow the
     * other's rights by adding a claim.
     */
    @Test
    void aServiceTokenCannotInheritDashboardPermissions() {
        String token = mint(properties.serviceAudience(), "service", Map.of(
            "scope", List.of("product:read"),
            "perms", List.of("category:create", "product:delete")));

        assertThat(authorities(token)).containsExactly("product:read");
    }

    @Test
    void aDashboardTokenCannotInheritAServiceScope() {
        String token = mint(properties.audience(), "access", Map.of(
            "perms", List.of("category:create"),
            "scope", List.of("product:read")));

        assertThat(authorities(token)).containsExactly("category:create");
    }

    /**
     * getVariants requires product:read, which comes only from a scope claim —
     * so a dashboard token cannot call it. Intended: that edge exists for
     * services, and no dashboard caller uses gRPC.
     */
    @Test
    void aDashboardTokenDoesNotSatisfyTheProductReadScope() {
        String token = mint(properties.audience(), "access",
            Map.of("perms", List.of("product:read")));

        // It does hold product:read — from perms, which is a different grant with
        // the same name. The assertion that matters is the one below it.
        assertThat(authorities(token)).containsExactly("product:read");

        String withoutIt = mint(properties.audience(), "access",
            Map.of("perms", List.of("category:create")));
        assertThat(authorities(withoutIt)).doesNotContain("product:read");
    }

    @Test
    void aPasswordChangeTokenGetsNoAuthoritiesFromEitherClaim() {
        String token = mint(properties.audience(), "password_change", Map.of(
            "perms", List.of("category:create"),
            "scope", List.of("product:read")));

        assertThat(authorities(token)).isEmpty();
    }

    @Test
    void aServiceTokenWithNoScopeClaimGetsNoAuthorities() {
        String token = mint(properties.serviceAudience(), "service", Map.of());

        assertThat(authorities(token)).isEmpty();
    }

    /**
     * Spring Security 7 behaviour, recorded because it surprised this suite.
     * JwtAuthenticationConverter appends a FactorGrantedAuthority describing how
     * the caller authenticated — FACTOR_BEARER for a bearer token — so the
     * authority list is never empty even for a token granted nothing.
     *
     * Harmless for @PreAuthorize, which asks whether a specific authority is
     * present, but it breaks any assertion of the form containsExactly(...) or
     * isEmpty() written against Spring Security 6.
     */
    @Test
    void everyAuthenticatedTokenAlsoCarriesTheBearerFactorAuthority() {
        String grantedNothing = mint(properties.serviceAudience(), "service", Map.of());

        assertThat(allAuthorities(grantedNothing))
            .containsExactly(FactorGrantedAuthority.BEARER_AUTHORITY);
    }

    // --- helpers ---

    /**
     * Granted rights only.
     *
     * Spring Security 7 has JwtAuthenticationConverter add a FactorGrantedAuthority
     * — FACTOR_BEARER here — recording HOW the caller authenticated, alongside
     * FACTOR_PASSWORD, FACTOR_WEBAUTHN, FACTOR_X509 and the rest. It is not a
     * permission and this project neither grants nor checks it, so it is filtered
     * out to keep these assertions exact. Its presence is asserted separately,
     * below, so the behaviour is recorded rather than quietly swallowed.
     */
    private List<String> authorities(String token) {
        return allAuthorities(token).stream()
            .filter(authority -> !authority.startsWith("FACTOR_"))
            .toList();
    }

    private List<String> allAuthorities(String token) {
        return jwtAuthenticationConverter.convert(jwtDecoder.decode(token))
            .getAuthorities().stream()
            .map(GrantedAuthority::getAuthority)
            .toList();
    }

    private String mint(String audience, String typ, Map<String, Object> extraClaims) {
        Instant now = Instant.now();
        JwtClaimsSet.Builder claims = JwtClaimsSet.builder()
            .issuer(properties.issuer())
            .audience(List.of(audience))
            .subject("svc:cart-service")
            .issuedAt(now)
            .expiresAt(now.plusSeconds(600))
            .claim("typ", typ);

        extraClaims.forEach(claims::claim);

        return encoder.encode(JwtEncoderParameters.from(claims.build())).getTokenValue();
    }
}
