package com.ministore.payment.repository;

import com.ministore.payment.domain.PaymentTransaction;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface PaymentTransactionRepository
    extends JpaRepository<PaymentTransaction, UUID> {

    /** One payment's history in order — uses the (payment_id, created_at) index. */
    List<PaymentTransaction> findByPaymentIdOrderByCreatedAtAsc(UUID paymentId);
}
