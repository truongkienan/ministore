package com.ministore.order.repository;

import com.ministore.order.domain.Order;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface OrderRepository extends JpaRepository<Order, UUID> {

    /**
     * The duplicate-submit recovery. Used ONLY after a unique-index violation has
     * already told us a row exists — never as a pre-insert check.
     *
     * Calling this first and inserting if absent is the read-then-write that
     * loses under concurrency: two submits with one key both see nothing, both
     * proceed, and one dies on the index as a 500. Backed by
     * uq_orders_customer_idempotency, so this lookup is an index hit.
     *
     * JOIN FETCH is not an optimisation here, it is required. The caller
     * serialises order.getItems() after this returns, by which time the
     * repository's own transaction has closed — and open-in-view is false, as it
     * should be. Without the fetch the collection is an uninitialised proxy and
     * mapping it throws LazyInitializationException.
     *
     * The create path needs no such query: there, items is the in-memory list
     * addItem() populated, never a proxy. That is why the happy path worked
     * while this one did not.
     */
    @Query("""
        select o from Order o
        left join fetch o.items
        where o.customerId = :customerId and o.idempotencyKey = :idempotencyKey
        """)
    Optional<Order> findByCustomerIdAndIdempotencyKey(@Param("customerId") UUID customerId,
                                                      @Param("idempotencyKey") String idempotencyKey);
}
