package com.ministore.inventory.service;

import com.ministore.inventory.domain.TransactionType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.UnexpectedRollbackException;

import java.util.UUID;

/**
 * Owns the retry loop, and is deliberately NOT @Transactional.
 *
 * A version conflict means another caller changed the row between our read and
 * our write. The right response is to read again and re-decide — the stock
 * situation has genuinely changed, and the second caller may now legitimately
 * fail for insufficient stock where it would have succeeded a moment earlier.
 * That re-evaluation is what stops concurrent reservations overselling.
 *
 * Retrying inside the transaction is impossible: once the version check fails
 * the transaction is rollback-only. Hence the separate executor bean — a
 * self-call would bypass the proxy and silently run without a new transaction.
 */
@Service
public class ReservationService {

    private static final Logger log = LoggerFactory.getLogger(ReservationService.class);
    private static final int MAX_ATTEMPTS = 5;

    private final StockMovementExecutor executor;

    public ReservationService(StockMovementExecutor executor) {
        this.executor = executor;
    }

    public ReservationOutcome reserve(UUID variantId, int quantity, String orderId) {
        return withRetry(variantId, quantity, orderId, TransactionType.RESERVE);
    }

    /** The order shipped: the hold becomes an actual stock reduction. */
    public ReservationOutcome confirm(UUID variantId, int quantity, String orderId) {
        return withRetry(variantId, quantity, orderId, TransactionType.SHIP);
    }

    /** Cancelled or payment failed: the hold goes away, the stock stays. */
    public ReservationOutcome release(UUID variantId, int quantity, String orderId) {
        return withRetry(variantId, quantity, orderId, TransactionType.RELEASE);
    }

    private ReservationOutcome withRetry(UUID variantId, int quantity,
                                         String orderId, TransactionType type) {
        RuntimeException last = null;

        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                return executor.attempt(variantId, quantity, orderId, type);
            } catch (OptimisticLockingFailureException ex) {
                last = ex;
                log.debug("Version conflict on {} for order {} (attempt {}/{})",
                    variantId, orderId, attempt, MAX_ATTEMPTS);
            } catch (DataIntegrityViolationException | UnexpectedRollbackException ex) {
                // The movement was already recorded by someone else and our
                // transaction died proving it. Safe to report as applied: the
                // unique constraint guarantees exactly one row exists.
                //
                // Handled here, outside the transaction, because inside it the
                // rollback-only flag makes any return path throw on commit.
                log.debug("Movement {} for order {} already applied concurrently", type, orderId);
                return ReservationOutcome.ALREADY_APPLIED;
            }
        }

        throw new IllegalStateException(
            "Could not apply " + type + " for order " + orderId
                + " after " + MAX_ATTEMPTS + " attempts", last);
    }
}
