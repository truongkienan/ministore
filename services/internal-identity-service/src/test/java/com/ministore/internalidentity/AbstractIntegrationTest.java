package com.ministore.internalidentity;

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

/**
 * Real PostgreSQL, not H2 or a mock. Every defect Phase 4 uncovered was invisible
 * without it: the citext cast direction, INET refusing a varchar parameter,
 * noRollbackFor discarding the lockout counter, JSONB double-encoding.
 *
 * The RSA pair is generated per run rather than committed, because .gitignore
 * excludes *.pem — a committed test key would be invisible to git and absent in CI.
 */
@SpringBootTest
public abstract class AbstractIntegrationTest {

    /**
     * One container for the whole JVM, started here and never stopped.
     *
     * @Testcontainers with @Container would stop it after each test class, but
     * Spring caches the application context across classes — the next class would
     * inherit a connection pool pointing at a container that no longer exists.
     * Ryuk removes this one when the JVM exits.
     */
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    static {
        POSTGRES.start();
    }

    private static Path privateKeyPath;
    private static Path publicKeyPath;

    @Autowired
    protected JdbcTemplate jdbc;

    @DynamicPropertySource
    static void keyPair(DynamicPropertyRegistry registry) throws Exception {
        if (privateKeyPath == null) {
            generateKeyPair();
        }
        registry.add("ministore.auth.private-key-path", () -> privateKeyPath.toString());
        registry.add("ministore.auth.public-key-path", () -> publicKeyPath.toString());

        // TASK-096 Stage B put a Kafka consumer in this service. Nothing in
        // the suite needs a broker: AuditEventConsumerTest invokes the
        // listener directly. auto-startup=false stops the container
        // retrying a connection in the background for the whole run, and
        // port 1 means an accidental real call fails instantly rather than
        // finding the broker running in Docker.
        registry.add("spring.kafka.bootstrap-servers", () -> "localhost:1");
        registry.add("spring.kafka.listener.auto-startup", () -> "false");
        registry.add("spring.kafka.admin.auto-create", () -> "false");
    }

    /**
     * Every test starts from the same state. The container is shared, so without
     * this a class would inherit whatever the previous one left behind — and which
     * class runs first is not something to depend on.
     *
     * Children first: internal_user_roles and internal_refresh_tokens reference
     * internal_users. roles, permissions and role_permissions are seeded by V2 and
     * deliberately left alone.
     */
    @BeforeEach
    void resetMutableTables() {
        jdbc.update("DELETE FROM audit_logs");
        jdbc.update("DELETE FROM internal_refresh_tokens");
        jdbc.update("DELETE FROM internal_user_roles");
        jdbc.update("DELETE FROM internal_users");
        jdbc.update("DELETE FROM service_clients");
    }

    private static void generateKeyPair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair pair = generator.generateKeyPair();

        privateKeyPath = writePem("PRIVATE KEY", pair.getPrivate().getEncoded(), "test-private");
        publicKeyPath = writePem("PUBLIC KEY", pair.getPublic().getEncoded(), "test-public");
    }

    private static Path writePem(String type, byte[] der, String prefix) throws IOException {
        String body = Base64.getMimeEncoder(64, System.lineSeparator().getBytes())
            .encodeToString(der);
        String pem = "-----BEGIN " + type + "-----" + System.lineSeparator()
            + body + System.lineSeparator()
            + "-----END " + type + "-----" + System.lineSeparator();

        Path file = Files.createTempFile(prefix, ".pem");
        file.toFile().deleteOnExit();
        Files.writeString(file, pem);
        return file;
    }
}
