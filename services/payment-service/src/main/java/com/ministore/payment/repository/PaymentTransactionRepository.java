package com.ministore.payment.repository;

import com.ministore.payment.domain.PaymentTransaction;
import org.springframework.data.jpa.repository.JpaRepository;

import com.ministore.payment.domain.TransactionType;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PaymentTransactionRepository
    extends JpaRepository<PaymentTransaction, UUID> {

    /** One payment's history in order — uses the (payment_id, created_at) index. */
    List<PaymentTransaction> findByPaymentIdOrderByCreatedAtAsc(UUID paymentId);

    /**
     * The transaction a PayPal webhook is about — TASK-106.
     *
     * `uq_payment_transactions_provider_ref` makes (provider_reference, type)
     * unique, so at most one row can match; `findFirst` rather than a scalar
     * return only because Spring Data will not promise that from the name.
     */
    Optional<PaymentTransaction> findFirstByProviderReferenceAndType(
        String providerReference, TransactionType type);
}
