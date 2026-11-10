package com.ministore.payment.repository;

import com.ministore.payment.domain.Payment;
import org.springframework.data.jpa.repository.JpaRepository;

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
}
