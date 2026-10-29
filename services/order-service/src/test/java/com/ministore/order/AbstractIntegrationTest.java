package com.ministore.order;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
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
 * order-service's test scaffolding, TASK-091.
 *
 * Real PostgreSQL via Testcontainers, so Flyway's V1 actually applies and the
 * CHECK constraints are the real ones. TASK-090's probe exercised them by hand;
 * from here the suite does it.
 *
 * TWO key pairs, which no other service's base class needs. order-service serves
 * both account domains (Change Log v8.9), so two decoders exist and each needs a
 * readable PEM or its bean fails and no context starts at all — even for tests
 * that only ever present a customer token.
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

    private static Path customerKeyPath;
    private static Path internalKeyPath;

    /**
     * Generated per run rather than committed, because .gitignore excludes
     * *.pem: a committed test key would be invisible to git and absent in CI.
     */
    @DynamicPropertySource
    static void tokenKeys(DynamicPropertyRegistry registry) throws Exception {
        if (customerKeyPath == null) {
            customerKeyPath = writePublicKeyPem(generate());
            internalKeyPath = writePublicKeyPem(generate());
        }

        registry.add("ministore.customer-token.issuer", () -> "https://auth.ministore.test/customer");
        registry.add("ministore.customer-token.audience", () -> "ministore-client");
        registry.add("ministore.customer-token.public-key-path", () -> customerKeyPath.toString());

        // A DIFFERENT pair, deliberately. Using one for both would make every
        // test pass while the cryptographic separation between the two account
        // domains was broken.
        registry.add("ministore.internal-token.issuer", () -> "https://auth.ministore.test/internal");
        registry.add("ministore.internal-token.audience", () -> "ministore-dashboard");
        registry.add("ministore.internal-token.service-audience", () -> "ministore-internal");
        registry.add("ministore.internal-token.public-key-path", () -> internalKeyPath.toString());

        // Never used: both gRPC stubs are replaced by mocks, and no test opens a
        // channel. Present because GrpcClientConfig builds them eagerly and
        // ServiceTokenProperties must bind to something.
        registry.add("ministore.service-token.base-url", () -> "http://localhost:1");
        registry.add("ministore.service-token.client-id", () -> "order-service");
        registry.add("ministore.service-token.client-secret", () -> "not-used-in-tests");
        registry.add("ministore.service-token.renew-before", () -> "PT1M");

        // Port 1, so an accidental real call fails immediately rather than
        // reaching a service that happens to be running on the developer's
        // machine and quietly making the test pass for the wrong reason.
        registry.add("ministore.upstream.cart-base-url", () -> "http://localhost:1");
        registry.add("ministore.upstream.customer-base-url", () -> "http://localhost:1");
        registry.add("ministore.upstream.timeout", () -> "PT3S");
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

        Path file = Files.createTempFile("order-test-public", ".pem");
        file.toFile().deleteOnExit();
        Files.writeString(file, pem);
        return file;
    }
}
