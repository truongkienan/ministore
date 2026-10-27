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

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Base64;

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

    private static Path publicKeyPath;

    /**
     * Kept, not discarded. Only the public half reaches the application, but a
     * test that needs to present a token has to sign one — and the private half
     * is the only thing that can. catalog's base class made the same change in
     * TASK-197 Stage 2 for the same reason.
     */
    private static KeyPair keyPair;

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
    static void customerTokenKey(DynamicPropertyRegistry registry) throws Exception {
        if (publicKeyPath == null) {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            keyPair = generator.generateKeyPair();
            publicKeyPath = writePem("PUBLIC KEY", keyPair.getPublic().getEncoded());
        }
        registry.add("ministore.customer-token.public-key-path", () -> publicKeyPath.toString());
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
