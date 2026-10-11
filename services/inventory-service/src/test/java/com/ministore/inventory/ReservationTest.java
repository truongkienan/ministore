package com.ministore.inventory;

import com.ministore.inventory.service.ReservationOutcome;
import com.ministore.inventory.service.ReservationService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * TASK-074 through ReservationService — the REST path, one variant at a time.
 * The whole-order Kafka path is OrderReservationTest.
 *
 * Deliberately NOT @Transactional. The executor runs REQUIRES_NEW, so a test
 * transaction would be a different transaction from the one under test, and
 * rolling it back at the end would discard work that production code commits —
 * hiding exactly the commit semantics v6.6 was built around. Isolation comes
 * from AbstractIntegrationTest's @BeforeEach deletes instead.
 */
class ReservationTest extends AbstractIntegrationTest {

    @Autowired
    ReservationService reservations;

    @Test
    void reserveHoldsStockWithoutMovingOnHand() {
        UUID variant = seedStock(100);
        String order = UUID.randomUUID().toString();

        assertThat(reservations.reserve(variant, 10, order))
            .isEqualTo(ReservationOutcome.APPLIED);

        assertThat(reservedFor(variant)).isEqualTo(10);
        assertThat(onHandFor(variant)).isEqualTo(100);
        assertThat(movementCount(order, "RESERVE")).isEqualTo(1);
    }

    @Test
    void aReplayedReserveIsAlreadyAppliedAndWritesNothing() {
        UUID variant = seedStock(100);
        String order = UUID.randomUUID().toString();
        reservations.reserve(variant, 10, order);

        assertThat(reservations.reserve(variant, 10, order))
            .isEqualTo(ReservationOutcome.ALREADY_APPLIED);

        assertThat(reservedFor(variant)).isEqualTo(10);
        assertThat(movementCount(order, "RESERVE")).isEqualTo(1);
    }

    /**
     * A replay does not touch the row at all, so @Version stays put. If this
     * starts failing, the idempotency check has moved to after the write.
     */
    @Test
    void aReplayedReserveDoesNotBumpTheVersion() {
        UUID variant = seedStock(100);
        String order = UUID.randomUUID().toString();
        reservations.reserve(variant, 10, order);
        long versionAfterFirst = versionFor(variant);

        reservations.reserve(variant, 10, order);

        assertThat(versionFor(variant)).isEqualTo(versionAfterFirst);
    }

    @Test
    void overReservingIsRefusedAndWritesNothing() {
        UUID variant = seedStock(5);
        String order = UUID.randomUUID().toString();

        assertThat(reservations.reserve(variant, 6, order))
            .isEqualTo(ReservationOutcome.INSUFFICIENT_STOCK);

        assertThat(reservedFor(variant)).isZero();
        assertThat(movementCount(order, "RESERVE")).isZero();
    }

    @Test
    void reservingExactlyWhatIsAvailableSucceeds() {
        UUID variant = seedStock(5);

        assertThat(reservations.reserve(variant, 5, UUID.randomUUID().toString()))
            .isEqualTo(ReservationOutcome.APPLIED);

        assertThat(reservedFor(variant)).isEqualTo(5);
    }

    /**
     * A variant with no stock row is refused, not created. Rows arrive from
     * ProductCreated; inventing one here would paper over a catalog event that
     * never landed.
     */
    @Test
    void anUnknownVariantIsRefusedRatherThanCreated() {
        UUID unknown = UUID.randomUUID();

        assertThat(reservations.reserve(unknown, 1, UUID.randomUUID().toString()))
            .isEqualTo(ReservationOutcome.UNKNOWN_VARIANT);

        Integer rows = jdbc.queryForObject(
            "SELECT count(*) FROM inventories WHERE variant_id = ?", Integer.class, unknown);
        assertThat(rows).isZero();
    }

    /** confirm means shipped: both quantities drop, so availability is unchanged. */
    @Test
    void confirmShipsTheHoldLeavingAvailabilityUnchanged() {
        UUID variant = seedStock(100);
        String order = UUID.randomUUID().toString();
        reservations.reserve(variant, 10, order);
        int availableWhileHeld = onHandFor(variant) - reservedFor(variant);

        assertThat(reservations.confirm(variant, 10, order))
            .isEqualTo(ReservationOutcome.APPLIED);

        assertThat(onHandFor(variant)).isEqualTo(90);
        assertThat(reservedFor(variant)).isZero();
        assertThat(onHandFor(variant) - reservedFor(variant)).isEqualTo(availableWhileHeld);
    }

    @Test
    void releaseReturnsTheHoldAndLeavesStockAlone() {
        UUID variant = seedStock(100);
        String order = UUID.randomUUID().toString();
        reservations.reserve(variant, 10, order);

        assertThat(reservations.release(variant, 10, order))
            .isEqualTo(ReservationOutcome.APPLIED);

        assertThat(reservedFor(variant)).isZero();
        assertThat(onHandFor(variant)).isEqualTo(100);
    }

    /**
     * Signed by effect on sellable stock, per v6.4 — which is why TASK-077 has
     * to negate a RESERVE row's quantity to learn what was held.
     */
    @Test
    void theLedgerIsSignedByEffectOnSellableStock() {
        UUID variant = seedStock(100);
        String order = UUID.randomUUID().toString();
        reservations.reserve(variant, 10, order);
        reservations.release(variant, 10, order);

        assertThat(quantityOf(order, "RESERVE")).isEqualTo(-10);
        assertThat(quantityOf(order, "RELEASE")).isEqualTo(10);
    }

    /**
     * The REST path publishes nothing, unlike the Kafka path. Deliberate, for
     * the reason v6.7 gives for release and ship: order-service only waits on
     * reservations it asked for, and a manual admin movement is not one. Pinned
     * here so the asymmetry reads as a decision rather than an omission.
     */
    @Test
    void theRestPathWritesNoOutboxEvent() {
        UUID variant = seedStock(100);

        reservations.reserve(variant, 10, UUID.randomUUID().toString());

        assertThat(outboxTypes()).isEmpty();
    }

    private long versionFor(UUID variantId) {
        return jdbc.queryForObject(
            "SELECT version FROM inventories WHERE variant_id = ?", Long.class, variantId);
    }

    private int quantityOf(String orderId, String type) {
        return jdbc.queryForObject("""
            SELECT quantity FROM inventory_transactions
            WHERE reference_id = ? AND type = ?
            """, Integer.class, orderId, type);
    }
}
