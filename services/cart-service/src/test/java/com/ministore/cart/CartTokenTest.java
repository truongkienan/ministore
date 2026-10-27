package com.ministore.cart;

import com.ministore.cart.config.CustomerTokenProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

import java.security.KeyPairGenerator;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * cart-service's JwtDecoder, TASK-088 — the gap Change Log v8.1 recorded as the
 * only untested decoder in the project.
 *
 * CartApiTest and WishlistApiTest both authenticate with the jwt() post-processor,
 * which bypasses decoding entirely, so nothing verified that a wrong-audience,
 * wrong-issuer or wrong-key token is refused. cart's path is permitAll for guest
 * carts, which makes the decoder the only thing standing between an anonymous
 * request and an authenticated one.
 */
class CartTokenTest extends AbstractIntegrationTest {

    @Autowired private JwtDecoder jwtDecoder;
    @Autowired private CustomerTokenProperties properties;

    private JwtEncoder trusted;

    @BeforeEach
    void buildEncoderFromTheTrustedKeyPair() {
        trusted = NimbusJwtEncoder.withKeyPair(testPublicKey(), testPrivateKey()).build();
    }

    @Test
    void aWellFormedCustomerTokenIsAccepted() {
        String token = mint(trusted, properties.issuer(), properties.audience(),
            Instant.now().plusSeconds(900));

        assertThat(jwtDecoder.decode(token).getSubject()).isNotNull();
    }

    /**
     * The guarantee that matters most, and the mirror image of what catalog and
     * inventory give in the other direction. An internal token presented here
     * fails at the SIGNATURE, before iss or aud is examined — the separation
     * between the two account domains is cryptographic, not a forgotten if.
     */
    @Test
    void aTokenSignedByAnotherKeyIsRejected() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var foreign = generator.generateKeyPair();

        JwtEncoder other = NimbusJwtEncoder.withKeyPair(
            (java.security.interfaces.RSAPublicKey) foreign.getPublic(),
            (java.security.interfaces.RSAPrivateKey) foreign.getPrivate()).build();

        String token = mint(other, properties.issuer(), properties.audience(),
            Instant.now().plusSeconds(900));

        assertThatThrownBy(() -> jwtDecoder.decode(token))
            .isInstanceOf(JwtException.class);
    }

    @Test
    void aDashboardAudienceIsRejected() {
        String token = mint(trusted, properties.issuer(), "ministore-dashboard",
            Instant.now().plusSeconds(900));

        assertThatThrownBy(() -> jwtDecoder.decode(token))
            .isInstanceOf(JwtException.class);
    }

    @Test
    void theServiceAudienceIsRejected() {
        // ministore-internal is for machine callers. cart-service PRESENTS one to
        // catalog and inventory, but it must never ACCEPT one — the direction
        // matters, and nothing on this side answers to a service token.
        String token = mint(trusted, properties.issuer(), "ministore-internal",
            Instant.now().plusSeconds(900));

        assertThatThrownBy(() -> jwtDecoder.decode(token))
            .isInstanceOf(JwtException.class);
    }

    @Test
    void anotherIssuerIsRejected() {
        String token = mint(trusted, "https://auth.elsewhere.invalid/customer",
            properties.audience(), Instant.now().plusSeconds(900));

        assertThatThrownBy(() -> jwtDecoder.decode(token))
            .isInstanceOf(JwtException.class);
    }

    @Test
    void anExpiredTokenIsRejected() {
        // Five minutes past, well beyond the validator's 60-second clock skew.
        String token = mint(trusted, properties.issuer(), properties.audience(),
            Instant.now().minusSeconds(300));

        assertThatThrownBy(() -> jwtDecoder.decode(token))
            .isInstanceOf(JwtException.class);
    }

    @Test
    void aTamperedSignatureIsRejected() {
        String token = mint(trusted, properties.issuer(), properties.audience(),
            Instant.now().plusSeconds(900));

        assertThatThrownBy(() -> jwtDecoder.decode(tamper(token)))
            .isInstanceOf(JwtException.class);
    }

    @Test
    void aMalformedTokenIsRejected() {
        assertThatThrownBy(() -> jwtDecoder.decode("not.a.jwt"))
            .isInstanceOf(JwtException.class);
    }

    // --- helpers ---

    private static String mint(JwtEncoder encoder, String issuer, String audience,
                               Instant expiresAt) {
        Instant now = Instant.now();

        // NimbusJwtEncoder asserts expiresAt is after issuedAt, so an expired
        // token has to be backdated rather than simply given a past expiry.
        Instant issuedAt = expiresAt.isBefore(now)
            ? expiresAt.minusSeconds(60)
            : now.minusSeconds(30);

        JwtClaimsSet claims = JwtClaimsSet.builder()
            .issuer(issuer)
            .audience(List.of(audience))
            .subject(UUID.randomUUID().toString())
            .issuedAt(issuedAt)
            .expiresAt(expiresAt)
            .id(UUID.randomUUID().toString())
            .claim("typ", "access")
            .build();

        return encoder.encode(JwtEncoderParameters.from(claims)).getTokenValue();
    }

    /**
     * Flips the FIRST signature character, not the last.
     *
     * TASK-198's lesson: the last base64url char of a 256-byte signature carries
     * only 2 significant bits, so 'A' -> 'B' changes only padding and the token
     * still verifies. The first char's six bits are all significant.
     */
    private static String tamper(String token) {
        int signature = token.lastIndexOf('.') + 1;
        char first = token.charAt(signature);
        return token.substring(0, signature)
            + (first == 'A' ? 'B' : 'A')
            + token.substring(signature + 1);
    }
}
