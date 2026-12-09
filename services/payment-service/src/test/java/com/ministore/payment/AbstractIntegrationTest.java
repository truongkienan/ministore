package com.ministore.payment;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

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
import java.util.UUID;

/**
 * payment-service's first test harness — TASK-102.
 *
 * No Redis, because this service caches nothing. Postgres, a JdbcTemplate, and
 * — since TASK-105 — a generated customer key pair.
 *
 * THE KEY PAIR ARRIVED WITH THE FIRST HTTP ENDPOINT, AND ITS ABSENCE TOOK THE
 * WHOLE MODULE DOWN IN CI. TASK-105 added `ministore.customer-token` to the
 * MAIN application.yml and not to the test one, which SHADOWS it rather than
 * merging — so `publicKeyPath` bound as null, `customerJwtDecoder` failed to
 * build, and every @SpringBootTest in the module failed with an
 * ApplicationContext error naming none of that. The same shadowing trap as
 * v11.75's duplicate key, one task later.
 *
 * Registered through @DynamicPropertySource rather than written into the test
 * yml because the path is a temp file that does not exist until the JVM starts.
 * Generated per run rather than committed: .gitignore excludes *.pem, so a
 * committed test key would be invisible to git and absent in CI.
 *
 * The container starts in a static initializer and is never stopped. @Container
 * would stop it per class while Spring caches the application context across
 * classes, leaving the second class pointed at a dead container — a defect this
 * project has already hit once.
 *
 * NO CACHE RESET HERE, unlike address-service's base class, and the absence is
 * deliberate: there is no cache. That matters because the version of this
 * pattern in address-service reset caches by iterating
 * CacheManager.getCacheNames(), which is populated lazily, so the reset silently
 * cleared nothing and produced a flake (Change Log v11.9). A harness should not
 * carry machinery for state its service does not have.
 */
@SpringBootTest
public abstract class AbstractIntegrationTest {

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    static {
        POSTGRES.start();
    }

    @Autowired
    protected JdbcTemplate jdbc;

    private static Path customerKeyPath;

    /**
     * The issuer and audience the decoder is configured with, as CONSTANTS.
     *
     * They were inline literals, which is fine while nothing signs a token and
     * wrong the moment something does: a token minted with a different spelling
     * than the decoder was configured with fails as an invalid issuer, which
     * looks exactly like the defect such a test is hunting. Same reason
     * order-service's base class names them — see its TASK-096 comment.
     */
    protected static final String CUSTOMER_ISSUER = "http://localhost:8091";
    protected static final String CUSTOMER_AUDIENCE = "ministore-client";

    /**
     * The PRIVATE half, retained — TASK-161. It used to be discarded the moment
     * the public PEM was written, and the comment here said why that was fine:
     * "the tests sign nothing — PayPalApiTest uses jwt(), which bypasses the
     * decoder entirely — so this exists to let the context start, not to
     * validate a token."
     *
     * That was accurate and it is exactly the gap. order-service's base class
     * carries the same correction from TASK-096, in stronger terms: **that
     * discard is why no test in this project had ever exercised a real token.**
     * `jwt()` installs an already-authenticated token and never calls the
     * decoder, so a suite built on it cannot tell a working signature check from
     * an absent one.
     *
     * `PaymentTokenTest` signs with this. Everything else in the module still
     * uses `jwt()`, deliberately: those tests are about ownership and state, and
     * a real token would add a signing step to each without adding an assertion.
     */
    private static KeyPair customerKeyPair;

    @DynamicPropertySource
    static void customerTokenKey(DynamicPropertyRegistry registry) throws Exception {
        if (customerKeyPath == null) {
            customerKeyPair = generate();
            customerKeyPath = writePublicKeyPem(customerKeyPair);
        }
        registry.add("ministore.customer-token.issuer", () -> CUSTOMER_ISSUER);
        registry.add("ministore.customer-token.audience", () -> CUSTOMER_AUDIENCE);
        registry.add("ministore.customer-token.public-key-path", () -> customerKeyPath.toString());
    }

    // --------------------------------------------- real tokens, TASK-161

    /** The pair the decoder trusts, for a token that must fail elsewhere. */
    protected static KeyPair customerTokenKeyPair() {
        return customerKeyPair;
    }

    /**
     * A token with full control of key, issuer, audience and expiry.
     *
     * The negative cases need claims signed by the TRUSTED key: a foreign pair
     * generated in the test fails at the signature, so the expiry or audience
     * under test is never examined and the assertion would hold with no
     * validator configured at all.
     *
     * typ=access throughout. It decides which claim authorities come from and
     * plays no part in decoding, and this service reads no authorities anyway —
     * a customer token carries none, and ownership is checked in the controller.
     */
    protected static String mintToken(KeyPair pair, String issuer, String audience,
                                      Instant expiresAt) throws Exception {
        Instant now = Instant.now();
        Instant issuedAt = expiresAt.isBefore(now) ? expiresAt.minusSeconds(60) : now;

        JWTClaimsSet claims = new JWTClaimsSet.Builder()
            .subject(UUID.randomUUID().toString())
            .issuer(issuer)
            .audience(audience)
            .issueTime(Date.from(issuedAt))
            .expirationTime(Date.from(expiresAt))
            .jwtID(UUID.randomUUID().toString())
            .claim("typ", "access")
            .build();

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

    private static Path writePublicKeyPem(KeyPair pair) throws IOException {
        String body = Base64.getMimeEncoder(64, System.lineSeparator().getBytes())
            .encodeToString(pair.getPublic().getEncoded());

        String pem = "-----BEGIN PUBLIC KEY-----" + System.lineSeparator()
            + body + System.lineSeparator()
            + "-----END PUBLIC KEY-----" + System.lineSeparator();

        Path file = Files.createTempFile("payment-test-public", ".pem");
        file.toFile().deleteOnExit();
        Files.writeString(file, pem);
        return file;
    }

    /**
     * Children before parents: payment_transactions references payments, which
     * references payment_methods.
     *
     * payment_methods is NOT deleted — it is reference data seeded by V1, the
     * two codes the store accepts, and `payments.method_code` is a foreign key
     * to it. Clearing it would make every subsequent insert fail. The same
     * reasoning address-service's harness records for the `units` table.
     */
    @BeforeEach
    void resetMutableTables() {
        jdbc.update("DELETE FROM payment_transactions");
        jdbc.update("DELETE FROM payments");
        jdbc.update("DELETE FROM outbox_events");
    }

    /**
     * A PENDING payment for a fresh order, returning its id.
     *
     * Every caller gets distinct order, customer and idempotency values, because
     * two of the three constraints under test are UNIQUE — a shared helper that
     * reused them would make the tests fail each other rather than their subject.
     */
    protected UUID insertPayment(String methodCode, String amount) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
            INSERT INTO payments
                (id, order_id, order_number, customer_id, method_code, status,
                 currency, amount, idempotency_key)
            VALUES (?, ?, ?, ?, ?, 'PENDING', 'USD', CAST(? AS NUMERIC), ?)
            """,
            id, UUID.randomUUID(), "MS-2026-" + id.toString().substring(0, 4),
            UUID.randomUUID(), methodCode, amount, "key-" + id);
        return id;
    }

    protected void insertTransaction(UUID paymentId, String type, String providerReference) {
        jdbc.update("""
            INSERT INTO payment_transactions
                (id, payment_id, type, status, amount, provider_reference)
            VALUES (?, ?, ?, 'SUCCESS', 10.0000, ?)
            """,
            UUID.randomUUID(), paymentId, type, providerReference);
    }
}
