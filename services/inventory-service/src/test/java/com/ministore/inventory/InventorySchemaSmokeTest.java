package com.ministore.inventory;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The migrations and the constraints they install. These are the backstops that
 * every service method relies on instead of trusting its own pre-checks, so they
 * are asserted directly rather than inferred from behaviour higher up.
 */
class InventorySchemaSmokeTest extends AbstractIntegrationTest {

    @Test
    void allMigrationsApplied() {
        Integer applied = jdbc.queryForObject(
            "SELECT count(*) FROM flyway_schema_history WHERE success = true", Integer.class);
        Integer failed = jdbc.queryForObject(
            "SELECT count(*) FROM flyway_schema_history WHERE success = false", Integer.class);

        // Five since TASK-216 added V5__outbox_aggregate_claim_index.sql;
        // four since TASK-143 added V4__scope_idempotency_key_to_orders.sql.
        // This failing on 3-vs-4, and then on 4-vs-5, was the correct outcome:
        // the count is here so a migration that silently does not run is
        // visible, and a migration that is added has to be acknowledged.
        assertThat(applied).isEqualTo(5);
        assertThat(failed).isZero();
    }

    @Test
    void theDefaultWarehouseIsSeeded() {
        assertThat(defaultWarehouse()).isNotNull();
    }

    @Test
    void reservedStockCannotGoNegative() {
        UUID variant = seedStock(10);

        assertThatThrownBy(() -> jdbc.update(
            "UPDATE inventories SET quantity_reserved = -1 WHERE variant_id = ?", variant))
            .isInstanceOf(DataIntegrityViolationException.class)
            .hasMessageContaining("ck_inventories_reserved_not_negative");
    }

    @Test
    void moreCannotBeReservedThanIsOnHand() {
        UUID variant = seedStock(10);

        assertThatThrownBy(() -> jdbc.update(
            "UPDATE inventories SET quantity_reserved = 11 WHERE variant_id = ?", variant))
            .isInstanceOf(DataIntegrityViolationException.class)
            .hasMessageContaining("ck_inventories_reserved_within_stock");
    }

    /**
     * The regression V3 exists for. The original three-column key made this
     * impossible, so a two-line order silently reserved one line and reported
     * the other as already applied — see v6.6.
     */
    @Test
    void oneOrderCanReserveTwoDifferentVariants() {
        UUID a = seedStock(10);
        UUID b = seedStock(10);
        String order = UUID.randomUUID().toString();

        insertMovement(a, "RESERVE", order);
        insertMovement(b, "RESERVE", order);

        assertThat(movementCount(order, "RESERVE")).isEqualTo(2);
    }

    @Test
    void theSameVariantCannotBeReservedTwiceForOneOrder() {
        UUID a = seedStock(10);
        String order = UUID.randomUUID().toString();
        insertMovement(a, "RESERVE", order);

        assertThatThrownBy(() -> insertMovement(a, "RESERVE", order))
            .isInstanceOf(DataIntegrityViolationException.class)
            .hasMessageContaining("uq_inventory_transactions_reference");
    }

    /**
     * What TASK-077 depends on: the type is part of the key, so a hold and the
     * release that closes it coexist for one order and one variant.
     */
    @Test
    void aReserveAndItsReleaseCoexistForOneVariant() {
        UUID a = seedStock(10);
        String order = UUID.randomUUID().toString();

        insertMovement(a, "RESERVE", order);
        insertMovement(a, "RELEASE", order);

        assertThat(movementCount(order, "RESERVE")).isEqualTo(1);
        assertThat(movementCount(order, "RELEASE")).isEqualTo(1);
    }

    /**
     * Unreferenced rows are exempt: reference_type and reference_id are nullable
     * and PostgreSQL treats NULLs as distinct in a unique constraint, so any
     * number of RECEIPT rows coexist. V1 calls this out as load-bearing, and it
     * would break if either column were made NOT NULL.
     */
    @Test
    void unreferencedMovementsAreNotConstrained() {
        UUID a = seedStock(10);

        insertUnreferencedReceipt(a);
        insertUnreferencedReceipt(a);

        Integer receipts = jdbc.queryForObject("""
            SELECT count(*) FROM inventory_transactions
            WHERE variant_id = ? AND type = 'RECEIPT' AND reference_id IS NULL
            """, Integer.class, a);
        assertThat(receipts).isEqualTo(2);
    }

    /** quantity is 0 here: these rows exist to test the key, not the arithmetic. */
    private void insertMovement(UUID variantId, String type, String orderId) {
        jdbc.update("""
            INSERT INTO inventory_transactions
                (id, variant_id, warehouse_id, type, quantity, reference_type, reference_id)
            VALUES (gen_random_uuid(), ?, ?, ?, 0, 'ORDER', ?)
            """, variantId, defaultWarehouse(), type, orderId);
    }

    private void insertUnreferencedReceipt(UUID variantId) {
        jdbc.update("""
            INSERT INTO inventory_transactions
                (id, variant_id, warehouse_id, type, quantity)
            VALUES (gen_random_uuid(), ?, ?, 'RECEIPT', 5)
            """, variantId, defaultWarehouse());
    }
}
