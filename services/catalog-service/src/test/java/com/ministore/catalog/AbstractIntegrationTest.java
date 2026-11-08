package com.ministore.catalog;

import com.redis.testcontainers.RedisContainer;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.util.Base64;

/**
 * A third near-copy of this setup rather than a shared test-jar from common. The
 * genuinely common part is the singleton Postgres container, about ten lines;
 * everything below it — Redis, the key pair, the media directory — is specific to
 * this service. Publishing a test-jar to share ten lines is more build machinery
 * than it buys. Revised trigger: extract when two services need the same
 * NON-TRIVIAL setup, not merely when a third service needs any setup.
 *
 * Containers are started in a static initializer and never stopped. @Container
 * would stop them per class while Spring caches the application context across
 * classes, leaving the second class with a pool pointing at a dead container —
 * the defect this project already hit once.
 *
 * Redis is real rather than spring.cache.type=none, because the cache
 * serialization path is where TASK-067's ClassCastException lived. A no-op cache
 * manager would have made that bug invisible to the suite.
 */
@SpringBootTest
public abstract class AbstractIntegrationTest {

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    @ServiceConnection
    static final RedisContainer REDIS =
        new RedisContainer(DockerImageName.parse("redis:8-alpine"));

    static {
        POSTGRES.start();
        REDIS.start();
    }

    private static Path publicKeyPath;

    /**
     * Kept rather than discarded, TASK-197 Stage 2. Only the public half reaches
     * the application, but a test that needs to present a token has to sign one,
     * and the private half is the only thing that can.
     */
    private static KeyPair keyPair;

    @Autowired
    protected JdbcTemplate jdbc;

    @DynamicPropertySource
    static void internalTokenKey(DynamicPropertyRegistry registry) throws Exception {
        if (publicKeyPath == null) {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            keyPair = generator.generateKeyPair();
            publicKeyPath = writePem("PUBLIC KEY", keyPair.getPublic().getEncoded());
        }
        registry.add("ministore.internal-token.public-key-path", () -> publicKeyPath.toString());

        // NO KAFKA PROPERTIES HERE, deliberately — TASK-201 put them in the
        // test application.yml instead.
        //
        // @DynamicPropertySource outranks a subclass's @TestPropertySource, and
        // OutboxRelayTest points bootstrap-servers at its embedded broker that
        // way. Registering the same key here would silently win and leave that
        // test running against a dead port — which is exactly the defect
        // Change Log v9.8 records against order-service, where the relay test
        // sat disabled while its annotation appeared to say otherwise.
        //
        // The test yml is the lowest-precedence layer, so a subclass can still
        // override it. That is already the pattern catalog uses for
        // ministore.outbox.relay.enabled.
    }

    /** The pair the application's decoder trusts. */
    protected static RSAPublicKey testPublicKey() {
        return (RSAPublicKey) keyPair.getPublic();
    }

    protected static RSAPrivateKey testPrivateKey() {
        return (RSAPrivateKey) keyPair.getPrivate();
    }

    /**
     * Children before parents. product_categories references both sides;
     * product_variants and product_images cascade from products but are deleted
     * explicitly so the order is readable rather than implied.
     */
    @BeforeEach
    void resetMutableTables() {
        jdbc.update("DELETE FROM outbox_events");
        jdbc.update("DELETE FROM product_categories");
        jdbc.update("DELETE FROM product_images");
        jdbc.update("DELETE FROM product_variants");
        jdbc.update("DELETE FROM products");
        jdbc.update("DELETE FROM categories");
        // units is reference data seeded by V3 and deliberately left alone.
    }

    private static Path writePem(String type, byte[] der) throws IOException {
        String body = Base64.getMimeEncoder(64, System.lineSeparator().getBytes())
            .encodeToString(der);
        String pem = "-----BEGIN " + type + "-----" + System.lineSeparator()
            + body + System.lineSeparator()
            + "-----END " + type + "-----" + System.lineSeparator();

        Path file = Files.createTempFile("catalog-test-public", ".pem");
        file.toFile().deleteOnExit();
        Files.writeString(file, pem);
        return file;
    }
}
