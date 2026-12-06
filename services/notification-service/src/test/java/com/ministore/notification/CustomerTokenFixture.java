package com.ministore.notification;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.springframework.test.context.DynamicPropertyRegistry;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.UUID;

/**
 * A storefront key pair for the tests — TASK-115.
 *
 * ---------------------------------------------------------------------------
 * ONE FIXTURE, BECAUSE EVERY CONTEXT IN THIS MODULE NOW NEEDS THE KEY.
 * ---------------------------------------------------------------------------
 * TASK-115 wires a resource server, so `customerJwtDecoder` must build before
 * any context starts — including the three test classes that never make an
 * HTTP request. Without the key they all fail at bean creation, which is
 * v11.77's trap: a property present only in `src/main` binds as null and takes
 * the whole module down with an error naming neither the yaml nor the
 * property.
 *
 * ---------------------------------------------------------------------------
 * GENERATED, NOT COMMITTED.
 * ---------------------------------------------------------------------------
 * `.gitignore` excludes `*.pem`, so a committed test key is invisible to git
 * and absent in CI. The path is a temp file that does not exist until the JVM
 * starts, which is also why this goes through `@DynamicPropertySource` rather
 * than into the test yml.
 *
 * The PRIVATE half stays here so `NotificationApiTest` can mint a genuinely
 * signed token: `jwt()` would bypass the decoder entirely, and then nothing
 * would show that the issuer and audience are actually checked.
 */
final class CustomerTokenFixture {

    static final String ISSUER = "http://localhost:8091";
    static final String AUDIENCE = "ministore-client";

    private static KeyPair keyPair;
    private static Path publicKeyPath;

    private CustomerTokenFixture() {
    }

    /** Register the three properties `CustomerTokenProperties` binds. */
    static synchronized void register(DynamicPropertyRegistry registry) {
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

        registry.add("ministore.customer-token.issuer", () -> ISSUER);
        registry.add("ministore.customer-token.audience", () -> AUDIENCE);
        registry.add("ministore.customer-token.public-key-path", () -> publicKeyPath.toString());
    }

    /**
     * A genuinely signed customer token for `subject`.
     *
     * Real signing rather than `jwt()`, so the decoder's issuer and audience
     * checks are exercised. A token this service should refuse can then be
     * produced by changing one claim, which a post-processor cannot do.
     */
    static String tokenFor(UUID subject) {
        return tokenFor(subject, ISSUER, AUDIENCE);
    }

    static String tokenFor(UUID subject, String issuer, String audience) {
        try {
            Instant now = Instant.now();
            JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer(issuer)
                .audience(List.of(audience))
                .subject(subject.toString())
                .issueTime(Date.from(now.minusSeconds(30)))
                .expirationTime(Date.from(now.plusSeconds(900)))
                .jwtID(UUID.randomUUID().toString())
                .claim("typ", "access")
                .build();

            SignedJWT jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256).build(), claims);
            jwt.sign(new RSASSASigner((RSAPrivateKey) keyPair.getPrivate()));
            return jwt.serialize();

        } catch (Exception e) {
            throw new IllegalStateException("could not sign a test token", e);
        }
    }

    private static Path writePublicKeyPem(KeyPair pair) throws IOException {
        String body = Base64.getMimeEncoder(64, System.lineSeparator().getBytes())
            .encodeToString(pair.getPublic().getEncoded());

        String pem = "-----BEGIN PUBLIC KEY-----" + System.lineSeparator()
            + body + System.lineSeparator()
            + "-----END PUBLIC KEY-----" + System.lineSeparator();

        Path file = Files.createTempFile("notification-test-public", ".pem");
        file.toFile().deleteOnExit();
        Files.writeString(file, pem);
        return file;
    }
}
