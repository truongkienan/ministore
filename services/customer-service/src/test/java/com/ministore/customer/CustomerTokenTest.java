package com.ministore.customer;

import com.ministore.customer.config.CustomerTokenProperties;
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
 * customer-service's JwtDecoder, TASK-088 — untested until now.
 *
 * Every other test in this service authenticates with the jwt() post-processor,
 * which populates the security context directly and bypasses decoding entirely.
 * That is the right tool for testing ownership, but it means nothing verified
 * that a wrong-audience, wrong-issuer or wrong-key token is actually refused —
 * and this decoder is the whole boundary between the customer domain and the
 * internal one.
 */
class CustomerTokenTest extends AbstractIntegrationTest {

    /*
     * BY NAME, NOT BY TYPE, SINCE TASK-205 ADDED A SECOND DECODER.
     *
     * This field was `JwtDecoder jwtDecoder` and the context stopped starting:
     * "expected single matching bean but found 2: customerJwtDecoder,
     * internalJwtDecoder". Spring falls back to the parameter or field NAME when
     * a type is ambiguous, so each injection point must now spell the decoder it
     * wants. A loud failure at startup rather than a quiet one — the alternative
     * would have been this class silently verifying the wrong decoder.
     */
    @Autowired private JwtDecoder customerJwtDecoder;

    /** TASK-205's chain. Present here to assert the separation BOTH ways. */
    @Autowired private JwtDecoder internalJwtDecoder;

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

        assertThat(customerJwtDecoder.decode(token).getSubject()).isNotNull();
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

        assertThatThrownBy(() -> customerJwtDecoder.decode(token))
            .isInstanceOf(JwtException.class);
    }

    @Test
    void aDashboardAudienceIsRejected() {
        String token = mint(trusted, properties.issuer(), "ministore-dashboard",
            Instant.now().plusSeconds(900));

        assertThatThrownBy(() -> customerJwtDecoder.decode(token))
            .isInstanceOf(JwtException.class);
    }

    @Test
    void theServiceAudienceIsRejected() {
        // ministore-internal is for machine callers. Nothing in this service
        // answers to one, so it must not pass here even though it is signed by
        // a key this project trusts elsewhere.
        String token = mint(trusted, properties.issuer(), "ministore-internal",
            Instant.now().plusSeconds(900));

        assertThatThrownBy(() -> customerJwtDecoder.decode(token))
            .isInstanceOf(JwtException.class);
    }

    @Test
    void anotherIssuerIsRejected() {
        String token = mint(trusted, "https://auth.elsewhere.invalid/customer",
            properties.audience(), Instant.now().plusSeconds(900));

        assertThatThrownBy(() -> customerJwtDecoder.decode(token))
            .isInstanceOf(JwtException.class);
    }

    @Test
    void anExpiredTokenIsRejected() {
        // Five minutes past, well beyond the validator's 60-second clock skew.
        String token = mint(trusted, properties.issuer(), properties.audience(),
            Instant.now().minusSeconds(300));

        assertThatThrownBy(() -> customerJwtDecoder.decode(token))
            .isInstanceOf(JwtException.class);
    }

    @Test
    void aTamperedSignatureIsRejected() {
        String token = mint(trusted, properties.issuer(), properties.audience(),
            Instant.now().plusSeconds(900));

        assertThatThrownBy(() -> customerJwtDecoder.decode(tamper(token)))
            .isInstanceOf(JwtException.class);
    }

    @Test
    void aMalformedTokenIsRejected() {
        assertThatThrownBy(() -> customerJwtDecoder.decode("not.a.jwt"))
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

    // ================================================================
    //  TASK-205: the separation asserted in BOTH directions
    // ================================================================

    /**
     * A CUSTOMER TOKEN IS REFUSED BY THE INTERNAL DECODER.
     *
     * Every test above checks that the customer decoder refuses foreign tokens.
     * TASK-205 added a second chain to this service, so the interesting question
     * became the reverse one: can a storefront token reach the staff endpoints?
     *
     * It cannot, and it fails at the SIGNATURE rather than at the issuer or the
     * audience — the two decoders are built from different key pairs, which is
     * what `authentication.md` means by "enforced by cryptography rather than by
     * remembering to write an `if`". The refusal therefore survives any mistake
     * in the claim validators.
     *
     * This is the assertion that would fail if someone "simplified" the two
     * decoders into one, which is the shape of mistake that looks like cleanup.
     */
    @Test
    void theInternalDecoderRefusesAWellFormedCustomerToken() {
        String token = mint(trusted, properties.issuer(), properties.audience(),
            Instant.now().plusSeconds(900));

        assertThatThrownBy(() -> internalJwtDecoder.decode(token))
            .isInstanceOf(JwtException.class);
    }

    /** And the customer decoder is the one that accepts it, so the above is not vacuous. */
    @Test
    void theCustomerDecoderAcceptsTheSameToken() {
        assertThat(customerJwtDecoder.decode(mint(trusted, properties.issuer(), properties.audience(),
            Instant.now().plusSeconds(900))).getSubject())
            .isNotBlank();
    }
}
