package com.ministore.payment;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Base64;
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
     * The storefront issuer's public key, for `customerJwtDecoder`.
     *
     * The tests sign nothing — `PayPalApiTest` uses `jwt()`, which bypasses the
     * decoder entirely — but the BEAN still has to build, and it cannot without
     * a readable PEM. So this exists to let the context start, not to validate
     * a token.
     */
    @DynamicPropertySource
    static void customerTokenKey(DynamicPropertyRegistry registry) throws Exception {
        if (customerKeyPath == null) {
            customerKeyPath = writePublicKeyPem(generate());
        }
        registry.add("ministore.customer-token.issuer", () -> "http://localhost:8091");
        registry.add("ministore.customer-token.audience", () -> "ministore-client");
        registry.add("ministore.customer-token.public-key-path", () -> customerKeyPath.toString());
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
