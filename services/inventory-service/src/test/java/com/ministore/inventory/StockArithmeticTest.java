package com.ministore.inventory;

import com.ministore.inventory.domain.Inventory;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The arithmetic on its own — no Spring, no database, no container.
 *
 * Fields are set by reflection because Inventory has no public constructor, and
 * that is not an oversight: rows are created by createIfAbsent's native INSERT
 * and only ever hydrated by Hibernate, so production code never builds one.
 * Reflection here is cheaper than adding a constructor that exists solely for
 * tests.
 */
class StockArithmeticTest {

    private static Inventory stock(int onHand, int reserved, int reorderLevel) {
        Inventory inventory = new Inventory() {
            // Inventory's constructor is protected for JPA; an anonymous
            // subclass is the least intrusive way to reach it.
        };
        ReflectionTestUtils.setField(inventory, "quantityOnHand", onHand);
        ReflectionTestUtils.setField(inventory, "quantityReserved", reserved);
        ReflectionTestUtils.setField(inventory, "reorderLevel", reorderLevel);
        return inventory;
    }

    @Test
    void availableIsOnHandMinusReserved() {
        assertThat(stock(100, 30, 0).available()).isEqualTo(70);
    }

    @Test
    void reserveHoldsStockWithoutMovingIt() {
        Inventory s = stock(100, 0, 0);
        s.reserve(10);

        assertThat(s.getQuantityReserved()).isEqualTo(10);
        assertThat(s.getQuantityOnHand()).isEqualTo(100);
        assertThat(s.available()).isEqualTo(90);
    }

    @Test
    void releaseReturnsTheHoldAndLeavesStockAlone() {
        Inventory s = stock(100, 10, 0);
        s.release(10);

        assertThat(s.getQuantityReserved()).isZero();
        assertThat(s.getQuantityOnHand()).isEqualTo(100);
        assertThat(s.available()).isEqualTo(100);
    }

    /** Both drop together, so shipping does not change what is sellable. */
    @Test
    void shipDropsBothAndLeavesAvailabilityUnchanged() {
        Inventory s = stock(100, 10, 0);
        int before = s.available();

        s.ship(10);

        assertThat(s.getQuantityOnHand()).isEqualTo(90);
        assertThat(s.getQuantityReserved()).isZero();
        assertThat(s.available()).isEqualTo(before);
    }

    @Test
    void canReserveAllowsExactlyWhatIsAvailable() {
        assertThat(stock(10, 0, 0).canReserve(10)).isTrue();
        assertThat(stock(10, 0, 0).canReserve(11)).isFalse();
    }

    @Test
    void canReserveCountsHeldStockAsUnavailable() {
        Inventory s = stock(10, 8, 0);

        assertThat(s.canReserve(2)).isTrue();
        assertThat(s.canReserve(3)).isFalse();
    }

    /**
     * The v6.3 case: 50 on hand looks healthy, but 45 of it is promised. The
     * comparison has to be on available or the dashboard under-reports.
     */
    @Test
    void belowReorderLevelComparesAvailableNotOnHand() {
        assertThat(stock(50, 45, 8).belowReorderLevel()).isTrue();
        assertThat(stock(50, 0, 8).belowReorderLevel()).isFalse();
    }

    @Test
    void atTheReorderLevelCountsAsBelowIt() {
        assertThat(stock(8, 0, 8).belowReorderLevel()).isTrue();
        assertThat(stock(9, 0, 8).belowReorderLevel()).isFalse();
    }

    /**
     * Release does not guard, deliberately — canReserve is the gate on the way
     * in and the ledger is the gate on the way out, which is why TASK-077 reads
     * RESERVE rows rather than trusting the event payload. If this ever starts
     * failing, something has added a guard and v6.7's reasoning needs revisiting.
     */
    @Test
    void releaseIsUnguardedAndTheLedgerIsWhatProtectsIt() {
        Inventory s = stock(10, 0, 0);
        s.release(5);

        assertThat(s.getQuantityReserved()).isEqualTo(-5);
    }

    // ---- TASK-143: manual receipts and corrections --------------------------

    @Test
    void applyDeltaAddsStockWithoutTouchingHolds() {
        Inventory s = stock(100, 30, 0);
        s.applyDelta(50);

        assertThat(s.getQuantityOnHand()).isEqualTo(150);
        assertThat(s.getQuantityReserved()).isEqualTo(30);
        assertThat(s.available()).isEqualTo(120);
    }

    @Test
    void applyDeltaRemovesStock() {
        Inventory s = stock(100, 0, 0);
        s.applyDelta(-40);

        assertThat(s.getQuantityOnHand()).isEqualTo(60);
    }

    @Test
    void canApplyDeltaAllowsAnythingThatStaysPositive() {
        assertThat(stock(100, 0, 0).canApplyDelta(-100)).isTrue();
        assertThat(stock(100, 0, 0).canApplyDelta(-101)).isFalse();
    }

    /**
     * THE CASE THAT SURPRISES PEOPLE, and the reason canApplyDelta exists
     * rather than a bare on_hand >= 0 check.
     *
     * ck_inventories_reserved_within_stock requires reserved <= on_hand, so
     * writing off 10 damaged units with 12 on hand and 8 reserved would leave
     * 2 against 8 — refused by the database. Catching it here turns a
     * constraint violation into a message naming the reserved quantity.
     */
    @Test
    void canApplyDeltaRefusesRemovingStockThatIsAlreadyReserved() {
        Inventory s = stock(12, 8, 0);

        assertThat(s.canApplyDelta(-10)).isFalse();
        // Down to exactly the reserved quantity is still fine.
        assertThat(s.canApplyDelta(-4)).isTrue();
        assertThat(s.canApplyDelta(-5)).isFalse();
    }

    @Test
    void canApplyDeltaAlwaysAllowsAnIncrease() {
        assertThat(stock(0, 0, 0).canApplyDelta(1)).isTrue();
        assertThat(stock(12, 12, 0).canApplyDelta(1_000)).isTrue();
    }
}
