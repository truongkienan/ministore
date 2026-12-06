package com.ministore.payment.repository;

import com.ministore.payment.domain.Payment;
import org.springframework.data.jpa.repository.JpaRepository;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.util.Optional;
import java.util.UUID;

public interface PaymentRepository extends JpaRepository<Payment, UUID> {

    /**
     * The only lookup TASK-103 needs: payment-events is keyed by orderId and
     * uq_payments_order guarantees at most one row, so this is a unique read
     * rather than a list that happens to hold one element.
     */
    Optional<Payment> findByOrderId(UUID orderId);

    boolean existsByOrderId(UUID orderId);

    /**
     * The payment for an order, locked against concurrent capture — TASK-108.
     *
     * -----------------------------------------------------------------------
     * WITHOUT THIS, THE DOUBLE-CAPTURE GUARD IS A RACE.
     * -----------------------------------------------------------------------
     * `PayPalPaymentService.capture` returns early when the payment is already
     * CAPTURED. Sequentially that is correct and it is what makes a retry
     * return the original result. **Concurrently it is not**: two requests —
     * an impatient shopper double-clicking, or a client retrying a request
     * that had in fact succeeded — both read AUTHORIZED, both pass the guard,
     * and both call PayPal.
     *
     * `PESSIMISTIC_WRITE` is `SELECT ... FOR UPDATE`, so the second request
     * blocks until the first commits and then reads CAPTURED. The guard
     * becomes true rather than merely usually true.
     *
     * **PayPal's `PayPal-Request-Id` is the second line of defence, not the
     * first.** It would make the duplicate capture a no-op at PayPal's end, so
     * no money moves twice either way — but this service would still write two
     * transaction rows and queue two `PaymentSucceeded` events, and
     * order-service would act on both. Correctness at our own boundary cannot
     * be delegated to the provider's.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Payment p where p.orderId = :orderId")
    Optional<Payment> findByOrderIdForUpdate(UUID orderId);
}