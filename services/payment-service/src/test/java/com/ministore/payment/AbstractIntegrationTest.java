package com.ministore.payment;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.util.UUID;

/**
 * payment-service's first test harness — TASK-102.
 *
 * The smallest in the project. No Redis (this service caches nothing), no key
 * pair and no token minting (these tests assert database constraints, not HTTP),
 * and no MockMvc. Just Postgres and a JdbcTemplate.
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
