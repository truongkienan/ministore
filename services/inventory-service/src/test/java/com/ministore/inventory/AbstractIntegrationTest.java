package com.ministore.inventory;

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
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

/**
 * A fourth near-copy of this setup rather than a shared test-jar from common,
 * for the reason v6.2 recorded: the genuinely shared part is the singleton
 * container, about ten lines. No Redis here — inventory does not cache.
 *
 * The container starts in a static initializer and is never stopped.
 * \@Container would stop it per class while Spring caches the application
 * context across classes, leaving the second class with a pool pointing at a
 * dead container — a defect this project has already hit once.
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
     * Kept, not discarded — TASK-143.
     *
     * The first version generated a pair, wrote the public half and dropped the
     * private one, which is why no test in this service had ever called an
     * authenticated endpoint: there was nothing to sign a token with. Holding
     * the pair lets a test mint one and exercise @PreAuthorize for real rather
     * than mocking an authentication and taking the guard on trust.
     * catalog-service's base already does this.
     */
    private static KeyPair keyPair;

    @Autowired
    protected JdbcTemplate jdbc;

    /**
     * SecurityConfig needs a JwtDecoder, which needs a real RSA public key on
     * disk. Generated once per JVM rather than per class, so the context is not
     * invalidated between test classes by a changing property value.
     */
    @DynamicPropertySource
    static void internalTokenKey(DynamicPropertyRegistry registry) throws Exception {
        if (publicKeyPath == null) {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            keyPair = generator.generateKeyPair();
            publicKeyPath = writePem("PUBLIC KEY", keyPair.getPublic().getEncoded());
        }
        registry.add("ministore.internal-token.public-key-path", () -> publicKeyPath.toString());
    }

    /** Children before parents, though nothing here has a foreign key to anything. */
    @BeforeEach
    void resetMutableTables() {
        jdbc.update("DELETE FROM outbox_events");
        jdbc.update("DELETE FROM inventory_transactions");
        jdbc.update("DELETE FROM inventories");
        // warehouses is reference data seeded by V2 and deliberately left alone.
    }

    protected static RSAPublicKey testPublicKey() {
        return (RSAPublicKey) keyPair.getPublic();
    }

    protected static RSAPrivateKey testPrivateKey() {
        return (RSAPrivateKey) keyPair.getPrivate();
    }

    /** The DEFAULT warehouse V2 seeds. Cast to text so the driver cannot surprise us. */
    protected UUID defaultWarehouse() {
        String id = jdbc.queryForObject(
            "SELECT id::text FROM warehouses WHERE code = 'DEFAULT'", String.class);
        return UUID.fromString(id);
    }

    /**
     * A stock row with real quantities, inserted directly — because nothing in
     * the service can produce one. RECEIPT and ADJUST exist in TransactionType
     * and in ck_inventory_transactions_type, but no endpoint, consumer or
     * service method writes either, and ProductCreated creates rows at zero.
     * Recorded as a gap in v6.7 and again in v9.7. TASK-143 finally closed it —
     * POST /api/v1/admin/stock/adjust writes RECEIPT and ADJUST — so this is no
     * longer the ONLY way to get stock on hand. It stays because a direct
     * INSERT is faster and does not couple every reservation test to the
     * adjustment endpoint's own rules.
     */
    protected UUID seedStock(int onHand) {
        UUID variantId = UUID.randomUUID();
        jdbc.update("""
            INSERT INTO inventories (variant_id, warehouse_id, quantity_on_hand, reorder_level)
            VALUES (?, ?, ?, 5)
            """, variantId, defaultWarehouse(), onHand);
        return variantId;
    }

    protected int reservedFor(UUID variantId) {
        return jdbc.queryForObject(
            "SELECT quantity_reserved FROM inventories WHERE variant_id = ?",
            Integer.class, variantId);
    }

    protected int onHandFor(UUID variantId) {
        return jdbc.queryForObject(
            "SELECT quantity_on_hand FROM inventories WHERE variant_id = ?",
            Integer.class, variantId);
    }

    protected int movementCount(String orderId, String type) {
        return jdbc.queryForObject("""
            SELECT count(*) FROM inventory_transactions
            WHERE reference_type = 'ORDER' AND reference_id = ? AND type = ?
            """, Integer.class, orderId, type);
    }

    protected void setOnHand(UUID variantId, int onHand) {
        jdbc.update("UPDATE inventories SET quantity_on_hand = ? WHERE variant_id = ?",
            onHand, variantId);
    }

    /**
     * Event types in the outbox, oldest first. The relay is off in tests, so
     * rows accumulate and can be asserted on directly — which is better than
     * reading the topic, because it separates "the event was produced" from
     * "the event was delivered".
     */
    protected List<String> outboxTypes() {
        return jdbc.queryForList(
            "SELECT event_type FROM outbox_events ORDER BY created_at", String.class);
    }

    /**
     * One field out of one event's payload, extracted by PostgreSQL.
     *
     * Not payload::text with string matching: payload is jsonb, which decomposes
     * the JSON and re-serializes it with a space after each colon and keys
     * reordered by length then bytewise. Extraction also cannot be fooled the
     * way a substring can — "quantity" = "10" does not match a stored 100.
     *
     * Numbers come back as text, so assert against "10" rather than 10.
     */
    protected String outboxField(String eventType, String field) {
        return jdbc.queryForObject("""
            SELECT payload ->> CAST(? AS text) FROM outbox_events
            WHERE event_type = ? ORDER BY created_at LIMIT 1
            """, String.class, field, eventType);
    }

    private static Path writePem(String type, byte[] der) throws IOException {
        String body = Base64.getMimeEncoder(64, System.lineSeparator().getBytes())
            .encodeToString(der);
        String pem = "-----BEGIN " + type + "-----" + System.lineSeparator()
            + body + System.lineSeparator()
            + "-----END " + type + "-----" + System.lineSeparator();

        Path file = Files.createTempFile("inventory-test-public", ".pem");
        file.toFile().deleteOnExit();
        Files.writeString(file, pem);
        return file;
    }
}
