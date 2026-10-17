package com.ministore.customer.repository;

import com.ministore.customer.domain.CustomerAddress;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CustomerAddressRepository extends JpaRepository<CustomerAddress, UUID> {

    /** Default first, then newest — the order a picker wants at checkout. */
    List<CustomerAddress> findByCustomerIdOrderByIsDefaultDescCreatedAtDesc(UUID customerId);

    /**
     * Both id AND customerId, always. Scoping the query by the caller means a
     * guessed id cannot reach another customer's address even if a check
     * elsewhere were bypassed — the same discipline TASK-080 uses for profiles.
     */
    Optional<CustomerAddress> findByIdAndCustomerId(UUID id, UUID customerId);

    boolean existsByCustomerId(UUID customerId);

    /**
     * Clears the current default before a new one is set. The partial unique
     * index forbids two defaults, so the order is not a style choice: setting
     * first would be rejected.
     *
     * A bulk update rather than load-and-mutate, so it is one statement and
     * cannot be defeated by a stale entity in the persistence context.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE CustomerAddress a SET a.isDefault = false "
        + "WHERE a.customerId = :customerId AND a.isDefault = true")
    int clearDefaultFor(@Param("customerId") UUID customerId);
}
