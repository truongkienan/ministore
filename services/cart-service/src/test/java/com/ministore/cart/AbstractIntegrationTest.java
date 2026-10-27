package com.ministore.cart;

import com.redis.testcontainers.RedisContainer;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import org.springframework.jdbc.core.JdbcTemplate;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.Set;

/**
 * Real Redis, because Redis IS the cart datastore here — not a cache. A mock or
 * an embedded substitute would hide the two things most worth testing: that
 * HINCRBY is atomic, and that the sliding EXPIRE is re-applied on every write.
 *
 * Postgres is started only to satisfy the datasource and JPA autoconfiguration.
 * TASK-084 writes no tables; wishlists arrive in TASK-087. A context that cannot
 * start is not a cheaper alternative.
 *
 * Containers start in a static initializer and are never stopped. @Container
 * would stop them per class while Spring caches the context across classes,
 * leaving the next class with a pool pointing at a dead container — a defect
 * this project has already hit once.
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
     * Kept, not discarded. Only the public half reaches the application, but a
     * test that needs to present a token has to sign one — and the private half
     * is the only thing that can. catalog's base class made the same change in
     * TASK-197 Stage 2 for the same reason.
     */
    private static KeyPair keyPair;

    @Autowired
    protected StringRedisTemplate redis;

    @Autowired
    protected JdbcTemplate jdbc;

    /**
     * The decoder needs a key even though no test presents a real token — the
     * jwt() request post-processor bypasses decoding entirely. Without a readable
     * PEM the JwtDecoder bean fails and no context starts at all.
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
     * Both datastores. Carts live in Redis and wishlists in PostgreSQL — two
     * engines in one service, deliberately, because they have opposite
     * durability requirements (Q-006).
     *
     * Every cart key rather than a FLUSHALL: the container is shared across
     * classes, and a blanket flush is a wider blast radius than this needs.
     *
     * wishlist_items before wishlists — the FK cascades, but deleting the child
     * explicitly keeps the order readable rather than implied.
     */
    @BeforeEach
    void resetBothStores() {
        Set<String> keys = redis.keys("cart:*");
        if (keys != null && !keys.isEmpty()) {
            redis.delete(keys);
        }
        jdbc.update("DELETE FROM wishlist_items");
        jdbc.update("DELETE FROM wishlists");
    }

    private static Path writePem(String type, byte[] der) throws IOException {
        String body = Base64.getMimeEncoder(64, System.lineSeparator().getBytes())
            .encodeToString(der);
        String pem = "-----BEGIN " + type + "-----" + System.lineSeparator()
            + body + System.lineSeparator()
            + "-----END " + type + "-----" + System.lineSeparator();

        Path file = Files.createTempFile("cart-test-public", ".pem");
        file.toFile().deleteOnExit();
        Files.writeString(file, pem);
        return file;
    }
}
