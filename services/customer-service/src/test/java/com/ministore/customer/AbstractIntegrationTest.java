package com.ministore.customer;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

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

/**
 * customer-service's first test scaffolding, TASK-088.
 *
 * The service was built across TASK-079, TASK-080, TASK-081 and TASK-056 with no
 * tests at all — 24 classes, including the ownership model that decides whether
 * one customer can read another's data. Change Log v8.7 records the scope
 * decision that brought it here.
 *
 * Real PostgreSQL, not H2. Every defect the other services' suites uncovered was
 * invisible without it: the citext cast direction, INET refusing a varchar
 * parameter, JSONB double-encoding, partial unique indexes.
 *
 * One container for the whole JVM, started here and never stopped. @Container
 * would stop it after each class while Spring caches the context across classes,
 * leaving the next one with a pool pointing at a dead container — a defect this
 * project has already hit.
 */
@SpringBootTest
public abstract class AbstractIntegrationTest {

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    static {
        POSTGRES.start();
    }

    /** Must match src/test/resources/application.yml. */
    private static final String INTERNAL_ISSUER = "https://auth.test.local/internal";
    private static final String INTERNAL_AUDIENCE = "ministore-dashboard-test";
    private static final String INTERNAL_SERVICE_AUDIENCE = "ministore-internal-test";

    private static Path publicKeyPath;
    private static Path internalPublicKeyPath;

    /**
     * Kept, not discarded. Only the public half reaches the application, but a
     * test that needs to present a token has to sign one — and the private half
     * is the only thing that can. catalog's base class made the same change in
     * TASK-197 Stage 2 for the same reason.
     */
    private static KeyPair keyPair;

    /**
     * A SECOND, DIFFERENT PAIR for TASK-205's internal chain.
     *
     * Different on purpose, and load-bearing: the two account domains are
     * separated by the fact that the two issuers sign with different keys, so a
     * suite using one pair for both would pass every test while that separation
     * was broken. order-service's base class records the same decision.
     */
    private static KeyPair internalKeyPair;

    @Autowired
    protected JdbcTemplate jdbc;

    /**
     * The decoder needs a readable PEM even though no test presents a real token
     * — the jwt() post-processor populates the security context directly. Without
     * one the JwtDecoder bean fails and no context starts at all.
     *
     * Generated per run rather than committed, because .gitignore excludes *.pem:
     * a committed test key would be invisible to git and absent in CI.
     */
    @DynamicPropertySource
    static void tokenKeys(DynamicPropertyRegistry registry) throws Exception {
        if (publicKeyPath == null) {
            keyPair = generate();
            internalKeyPair = generate();
            publicKeyPath = writePem("PUBLIC KEY", keyPair.getPublic().getEncoded());
            internalPublicKeyPath =
                writePem("PUBLIC KEY", internalKeyPair.getPublic().getEncoded());
        }
        registry.add("ministore.customer-token.public-key-path", () -> publicKeyPath.toString());
        registry.add("ministore.internal-token.public-key-path",
            () -> internalPublicKeyPath.toString());
    }

    /**
     * A signed STOREFRONT token, for the tests that need a real one in a real
     * header rather than `jwt()`'s pre-authenticated stand-in.
     *
     * The issuer and audience come from the properties file, not from constants
     * here, because `CustomerTokenTest` reads them from the bound properties and
     * two sources for one value is how they come to disagree.
     */
    protected static String customerToken(UUID subject) throws Exception {
        return sign(keyPair, "https://auth.test.local/customer",
            "ministore-storefront-test", subject, null, java.util.List.of());
    }

    /**
     * A signed DASHBOARD token — TASK-205.
     *
     * A REAL SIGNED TOKEN IN A REAL HEADER, not `jwt()`. That post-processor
     * installs an already-authenticated token and never invokes the decoder, so
     * a suite built on it cannot tell a working signature check from an absent
     * one — and the whole claim this chain makes is that a customer token fails
     * at the signature. order-service's InternalOrderApiTest records the same
     * reasoning at length.
     */
    protected static String internalToken(UUID subject, String... perms) throws Exception {
        return sign(internalKeyPair, INTERNAL_ISSUER, INTERNAL_AUDIENCE,
            subject, "access", List.of(perms));
    }

    /**
     * A token signed with the CUSTOMER key but otherwise shaped like an internal
     * one — the exact forgery the two-key design exists to refuse.
     */
    protected static String customerKeyedInternalToken(UUID subject, String... perms)
        throws Exception {
        return sign(keyPair, INTERNAL_ISSUER, INTERNAL_AUDIENCE,
            subject, "access", List.of(perms));
    }

    /** An internal token with a `typ` the converter maps no authorities for. */
    protected static String internalTokenWithoutTyp(UUID subject, String... perms)
        throws Exception {
        return sign(internalKeyPair, INTERNAL_ISSUER, INTERNAL_AUDIENCE,
            subject, null, List.of(perms));
    }

    /** A SERVICE token: its authorities come from `scopes`, not `perms`. */
    protected static String internalServiceToken(UUID subject, String... scopes)
        throws Exception {
        return signScoped(internalKeyPair, INTERNAL_SERVICE_AUDIENCE, subject, List.of(scopes));
    }

    private static String sign(KeyPair pair,
                               String issuer,
                               String audience,
                               UUID subject,
                               String typ,
                               List<String> perms) throws Exception {
        JWTClaimsSet.Builder claims = baseClaims(issuer, audience, subject);

        if (typ != null) {
            claims.claim("typ", typ);
        }
        if (!perms.isEmpty()) {
            claims.claim("perms", perms);
        }

        return serialize(pair, claims.build());
    }

    private static String signScoped(KeyPair pair,
                                     String audience,
                                     UUID subject,
                                     List<String> scopes) throws Exception {
        /*
         * "scope", SINGULAR - AND THIS TEST HELPER WAS THE REASON THE DEFECT
         * SURVIVED (TASK-185).
         *
         * TokenService, the real issuer, writes `.claim("scope", scopes)`. This
         * helper wrote "scopes", matching what JwtDecoderConfig read - so the
         * suite and the implementation agreed with each other and both were
         * wrong. `aServiceTokenWithTheScopeIsAccepted` passed throughout, while
         * a REAL service token was refused 403 by this service and the email
         * channel never delivered a message.
         *
         * That is the whole argument for the cross-module guards: a test that
         * mints its own tokens can only ever check the service against itself.
         * `TokenClaimCoverageTest` in `common` now compares what issuers write
         * against what services read, which is the only place the mismatch was
         * visible.
         */
        JWTClaimsSet claims = baseClaims(INTERNAL_ISSUER, audience, subject)
            .claim("typ", "service")
            .claim("scope", scopes)
            .build();

        return serialize(pair, claims);
    }

    private static JWTClaimsSet.Builder baseClaims(String issuer, String audience, UUID subject) {
        Instant now = Instant.now();
        return new JWTClaimsSet.Builder()
            .subject(subject.toString())
            .issuer(issuer)
            .audience(audience)
            .issueTime(Date.from(now))
            .expirationTime(Date.from(now.plusSeconds(300)));
    }

    private static String serialize(KeyPair pair, JWTClaimsSet claims) throws Exception {
        SignedJWT jwt = new SignedJWT(
            new JWSHeader.Builder(JWSAlgorithm.RS256).build(), claims);
        jwt.sign(new RSASSASigner(pair.getPrivate()));
        return jwt.serialize();
    }

    private static KeyPair generate() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }

    /** The pair this service's decoder trusts. */
    protected static RSAPublicKey testPublicKey() {
        return (RSAPublicKey) keyPair.getPublic();
    }

    protected static RSAPrivateKey testPrivateKey() {
        return (RSAPrivateKey) keyPair.getPrivate();
    }

    /**
     * Children first: customer_addresses references customers. The container is
     * shared, so without this a class would inherit whatever the previous one
     * left behind — and which class runs first is not something to depend on.
     */
    @BeforeEach
    void resetMutableTables() {
        jdbc.update("DELETE FROM customer_addresses");
        jdbc.update("DELETE FROM customers");
    }

    private static Path writePem(String type, byte[] der) throws IOException {
        String body = Base64.getMimeEncoder(64, System.lineSeparator().getBytes())
            .encodeToString(der);
        String pem = "-----BEGIN " + type + "-----" + System.lineSeparator()
            + body + System.lineSeparator()
            + "-----END " + type + "-----" + System.lineSeparator();

        Path file = Files.createTempFile("customer-test-public", ".pem");
        file.toFile().deleteOnExit();
        Files.writeString(file, pem);
        return file;
    }
}
