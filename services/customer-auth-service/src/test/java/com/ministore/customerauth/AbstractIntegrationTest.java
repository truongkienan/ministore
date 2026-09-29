package com.ministore.customerauth;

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
 * Deliberately a near-copy of the internal-identity equivalent rather than a
 * shared base class. Sharing it would mean publishing a test-jar from common,
 * which is more machinery than two services justify. Revisit when a third needs it.
 */
@SpringBootTest
public abstract class AbstractIntegrationTest {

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
    }

    /** Children before parents: refresh_tokens references customer_credentials. */
    @BeforeEach
    void resetMutableTables() {
        jdbc.update("DELETE FROM outbox_events");
        jdbc.update("DELETE FROM refresh_tokens");
        jdbc.update("DELETE FROM customer_credentials");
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
