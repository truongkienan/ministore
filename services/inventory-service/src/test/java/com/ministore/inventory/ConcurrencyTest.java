package com.ministore.inventory;

import com.ministore.inventory.service.OrderClosureService;
import com.ministore.inventory.service.OrderReservationService;
import com.ministore.inventory.service.ReservationOutcome;
import com.ministore.inventory.service.ReservationService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.IntFunction;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The tests TASK-078 exists for. Both defects in v6.4 were invisible to every
 * sequential test and surfaced only under real threads, so these use a real
 * pool and a start latch rather than simulating contention.
 *
 * Any exception on a worker thread comes back out of Future.get as an
 * ExecutionException and fails the test. That is deliberate: v6.4's seven
 * exhausted-retry failures and nine UnexpectedRollbackExceptions would both
 * appear here as errors rather than as quietly wrong numbers.
 */
class ConcurrencyTest extends AbstractIntegrationTest {

    @Autowired
    ReservationService reservations;

    @Autowired
    OrderReservationService orders;

    @Autowired
    OrderClosureService closures;

    /**
     * No oversell. Twenty callers, ten units, one each: exactly ten succeed and
     * ten are refused, with no caller receiving an error. Optimistic locking
     * alone failed this — twenty threads on one row lose the version race
     * repeatedly and exhaust their retries, which is why the row is locked
     * pessimistically.
     */
    @Test
    void twentyThreadsCompetingForTenUnitsDoNotOversell() throws Exception {
        UUID variant = seedStock(10);

        List<ReservationOutcome> outcomes = runConcurrently(20,
            i -> reservations.reserve(variant, 1, UUID.randomUUID().toString()));

        assertThat(outcomes).filteredOn(o -> o == ReservationOutcome.APPLIED).hasSize(10);
        assertThat(outcomes)
            .filteredOn(o -> o == ReservationOutcome.INSUFFICIENT_STOCK).hasSize(10);
        assertThat(reservedFor(variant)).isEqualTo(10);
        assertThat(onHandFor(variant)).isEqualTo(10);
        assertThat(ledgerRowsFor(variant)).isEqualTo(10);
    }

    /** Forty callers, same ten units. The arithmetic must not drift with load. */
    @Test
    void fortyThreadsReachTheSameEndState() throws Exception {
        UUID variant = seedStock(10);

        List<ReservationOutcome> outcomes = runConcurrently(40,
            i -> reservations.reserve(variant, 1, UUID.randomUUID().toString()));

        assertThat(outcomes).filteredOn(o -> o == ReservationOutcome.APPLIED).hasSize(10);
        assertThat(reservedFor(variant)).isEqualTo(10);
        assertThat(ledgerRowsFor(variant)).isEqualTo(10);
    }

    /**
     * Idempotency under contention: twenty deliveries of ONE order id. The
     * pre-check alone cannot do this — all twenty pass it before any commits —
     * so the row is locked first and the unique constraint stands behind it.
     */
    @Test
    void twentyDeliveriesOfOneOrderWriteExactlyOneRow() throws Exception {
        UUID variant = seedStock(100);
        String order = UUID.randomUUID().toString();

        List<ReservationOutcome> outcomes = runConcurrently(20,
            i -> reservations.reserve(variant, 1, order));

        assertThat(outcomes).filteredOn(o -> o == ReservationOutcome.APPLIED).hasSize(1);
        assertThat(outcomes)
            .filteredOn(o -> o == ReservationOutcome.ALREADY_APPLIED).hasSize(19);
        assertThat(reservedFor(variant)).isEqualTo(1);
        assertThat(movementCount(order, "RESERVE")).isEqualTo(1);
    }

    /**
     * Deadlock avoidance. Half the orders list the two variants in one order and
     * half in the reverse; without attemptOrder's sorted lock order each half
     * would hold the row the other needs. PostgreSQL would abort one side with a
     * DeadlockLoserDataAccessException, which no retry loop here catches, so
     * this test would error rather than merely slow down.
     */
    @Test
    void ordersSharingVariantsInOppositeOrderDoNotDeadlock() throws Exception {
        UUID a = seedStock(1000);
        UUID b = seedStock(1000);
        int threads = 20;

        List<Boolean> reserved = runConcurrently(threads, i -> {
            Map<UUID, Integer> lines = new LinkedHashMap<>();
            if (i % 2 == 0) {
                lines.put(a, 1);
                lines.put(b, 1);
            } else {
                lines.put(b, 1);
                lines.put(a, 1);
            }
            return orders.reserveForOrder(UUID.randomUUID(), lines).reserved();
        });

        assertThat(reserved).containsOnly(true);
        assertThat(reservedFor(a)).isEqualTo(threads);
        assertThat(reservedFor(b)).isEqualTo(threads);
    }

    /**
     * A release and a shipment racing for the same hold. closeOrder reads the
     * ledger before taking the lock, so both can see the hold open — and the
     * constraints are what make that safe rather than the lock: whichever
     * commits second violates either the unique key (same type) or
     * ck_inventories_reserved_not_negative (the other type), and
     * OrderClosureService turns that into "already closed".
     */
    @Test
    void aReleaseAndAShipRacingForOneHoldCloseItExactlyOnce() throws Exception {
        UUID variant = seedStock(100);
        String order = UUID.randomUUID().toString();
        reservations.reserve(variant, 10, order);
        UUID orderId = UUID.fromString(order);

        List<Integer> closed = runConcurrently(10, i -> i % 2 == 0
            ? closures.releaseForOrder(orderId)
            : closures.shipForOrder(orderId));

        assertThat(closed.stream().mapToInt(Integer::intValue).sum()).isEqualTo(1);
        assertThat(reservedFor(variant)).isZero();

        Integer closingRows = jdbc.queryForObject("""
            SELECT count(*) FROM inventory_transactions
            WHERE reference_id = ? AND type IN ('RELEASE', 'SHIP')
            """, Integer.class, order);
        assertThat(closingRows).isEqualTo(1);
    }

    private int ledgerRowsFor(UUID variantId) {
        return jdbc.queryForObject(
            "SELECT count(*) FROM inventory_transactions WHERE variant_id = ?",
            Integer.class, variantId);
    }

    /**
     * Every worker blocks on one latch so they contend rather than queue. Hikari
     * caps the pool below the thread count, which is fine: a thread waiting on a
     * row lock holds its own connection and will get the lock once the holder
     * commits, so the pool drains in waves instead of deadlocking.
     */
    private <T> List<T> runConcurrently(int threads, IntFunction<T> work) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<T>> futures = new ArrayList<>();

        try {
            for (int i = 0; i < threads; i++) {
                int index = i;
                futures.add(pool.submit(() -> {
                    start.await();
                    return work.apply(index);
                }));
            }
            start.countDown();

            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get(60, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }
}
