package com.ministore.inventory.service;

import com.ministore.inventory.domain.TransactionType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.UnexpectedRollbackException;

import java.util.UUID;

/**
 * Retry loop for closing an order's holds, deliberately NOT @Transactional —
 * the same reason as ReservationService and OrderReservationService: once a
 * version check fails the transaction is rollback-only, so a retry has to start
 * a fresh one from outside the boundary. A self-call would bypass the proxy and
 * silently run with no new transaction at all.
 */
@Service
public class OrderClosureService {

    private static final Logger log = LoggerFactory.getLogger(OrderClosureService.class);
    private static final int MAX_ATTEMPTS = 5;

    private final StockMovementExecutor executor;

    public OrderClosureService(StockMovementExecutor executor) {
        this.executor = executor;
    }

    /** Cancelled, for any reason: every open hold goes back to available. */
    public int releaseForOrder(UUID orderId) {
        return withRetry(orderId, TransactionType.RELEASE);
    }

    /** Shipped: every open hold becomes a real reduction in stock on hand. */
    public int shipForOrder(UUID orderId) {
        return withRetry(orderId, TransactionType.SHIP);
    }

    private int withRetry(UUID orderId, TransactionType type) {
        RuntimeException last = null;

        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                return executor.closeOrder(orderId.toString(), type);
            } catch (OptimisticLockingFailureException ex) {
                last = ex;
                log.debug("Version conflict on {} for order {} (attempt {}/{})",
                    type, orderId, attempt, MAX_ATTEMPTS);
            } catch (DataIntegrityViolationException | UnexpectedRollbackException ex) {
                // A concurrent delivery closed these holds and our transaction
                // died proving it. The unique constraint guarantees one closing
                // row per order and variant, so nothing is left to do.
                log.debug("Order {} already closed by a concurrent {}", orderId, type);
                return 0;
            }
        }

        throw new IllegalStateException(
            "Could not " + type + " order " + orderId + " after " + MAX_ATTEMPTS + " attempts",
            last);
    }
}
