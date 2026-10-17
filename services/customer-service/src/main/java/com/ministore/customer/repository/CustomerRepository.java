package com.ministore.customer.repository;

import com.ministore.customer.domain.Customer;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.UUID;

public interface CustomerRepository extends JpaRepository<Customer, UUID> {

    /**
     * ON CONFLICT DO NOTHING rather than catching a duplicate-key violation.
     * v6.4 showed why: a constraint violation marks the transaction
     * rollback-only, so the commit throws even when the exception is caught.
     * Not causing the violation beats handling it.
     *
     * DO NOTHING and never DO UPDATE, and here the reason is sharper than it
     * was for inventory. TASK-080 lets a customer edit their own profile, so a
     * replayed CustomerRegistered with DO UPDATE would reset full_name to
     * whatever they typed at registration and wipe the phone, gender, date of
     * birth and avatar they have since set. The event carries no newer
     * information than the row already holds.
     *
     * created_at and updated_at are left to their DEFAULT now().
     */
    @Modifying
    @Query(value = """
        INSERT INTO customers (id, email, full_name)
        VALUES (:id, :email, :fullName)
        ON CONFLICT (id) DO NOTHING
        """, nativeQuery = true)
    int createIfAbsent(@Param("id") UUID id,
                       @Param("email") String email,
                       @Param("fullName") String fullName);
}
