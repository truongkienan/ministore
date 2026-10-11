package com.ministore.inventory.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.UnexpectedRollbackException;

import java.util.Map;
import java.util.UUID;

/**
 * Retry loop for a whole order, deliberately NOT @Transactional — the same
 * reason as ReservationService: once a version check fails the transaction is
 * rollback-only, so a retry must start a fresh one from outside the boundary.
 *
 * The whole order is retried as a unit. Re-reading is the right response to a
 * conflict: another order may have taken the stock in between, and the second
 * attempt must re-decide against what is actually there rather than replay a
 * decision made on stale numbers.
 */
@Service
public class OrderReservationService {

    private static final Logger log = LoggerFactory.getLogger(OrderReservationService.class);
    private static final int MAX_ATTEMPTS = 5;

    private final StockMovementExecutor executor;

    public OrderReservationService(StockMovementExecutor executor) {
        this.executor = executor;
    }

    public OrderReservationResult reserveForOrder(UUID orderId, Map<UUID, Integer> lines) {
        RuntimeException last = null;

        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                return executor.attemptOrder(orderId.toString(), lines);
            } catch (OptimisticLockingFailureException ex) {
                last = ex;
                log.debug("Version conflict reserving order {} (attempt {}/{})",
                    orderId, attempt, MAX_ATTEMPTS);
            } catch (DataIntegrityViolationException | UnexpectedRollbackException ex) {
                // Another delivery of the same OrderCreated got there first.
                // The unique constraint guarantees exactly one reservation per
                // order and variant, so reporting success is accurate.
                log.debug("Order {} already reserved by a concurrent delivery", orderId);
                return OrderReservationResult.success();
            }
        }

        throw new IllegalStateException(
            "Could not reserve order " + orderId + " after " + MAX_ATTEMPTS + " attempts", last);
    }
}
