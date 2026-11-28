package com.ministore.customer.repository;

import com.ministore.customer.domain.Customer;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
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

    // ------------------------------------- TASK-205, the dashboard's staff list

    /**
     * One page of customers for the dashboard, newest profile first, optionally
     * filtered by an email prefix, a name prefix or an exact phone.
     *
     * A @Query WITH NULLABLE PARAMETERS RATHER THAN A SPECIFICATION, which is
     * the OPPOSITE of what order-service chose — so the reason matters.
     * `OrderRepository` records two failures that pushed the dashboard order
     * search to a Specification, and neither applies here:
     *
     *   1. `(:placedFrom is null or ...)` rendered one named parameter as two
     *      JDBC binds, one of which carried no type. **THIS DID RECUR HERE, AND
     *      ON STRINGS** — `OrderRepository` says "Enums and strings survived
     *      it; Instant did not", and that is true of the usage there and
     *      MISLEADING as a general rule. The real condition is a bind position
     *      with no type CONTEXT, and `lower(?)` is one: PostgreSQL inferred
     *      `bytea` and answered "function lower(bytea) does not exist".
     *      Casting only the `is null` occurrence was not enough, because the
     *      parameter appears TWICE and each occurrence is typed
     *      independently — so EVERY occurrence is cast below, which is the
     *      actual fix rather than a Specification.
     *   2. Hibernate emitted `like ? escape ''` — an EMPTY escape character,
     *      which in PostgreSQL means no escape processing — so escaping the
     *      user's `%` and `_` in Java did nothing. **CONFIRMED STILL TRUE HERE**,
     *      in the SQL this very query generates: `like (lower(?)||'%') escape
     *      ''`. Avoided by not needing an escape clause at all — the service
     *      STRIPS the wildcard characters rather than escaping them, which
     *      cannot be defeated by an empty escape character. A support agent
     *      typing `%` wants no results, not every row.
     *
     * What remains is three optional filters in one readable statement, where a
     * Specification would be an assembled predicate chain for no gain.
     *
     * lower() ON THE COLUMNS, matching V3's index expressions exactly. An index
     * on `lower(email) text_pattern_ops` is used only by a predicate that also
     * says `lower(email)`, and a mismatch is a sequential scan that raises
     * nothing — invisible on a development database with four rows.
     *
     * PHONE IS MATCHED EXACTLY, not by prefix: `idx_customers_phone` is a plain
     * btree on the raw column from V1, so a prefix LIKE could not use it, and a
     * partial phone number is not a useful search anyway.
     */
    @Query("""
        select c from Customer c
        where (cast(:emailPrefix as string) is null
                 or lower(c.email) like lower(cast(:emailPrefix as string)) || '%')
          and (cast(:namePrefix as string) is null
                 or lower(c.fullName) like lower(cast(:namePrefix as string)) || '%')
          and (cast(:phone as string) is null or c.phone = cast(:phone as string))
        order by c.createdAt desc
        """)
    Page<Customer> search(@Param("emailPrefix") String emailPrefix,
                          @Param("namePrefix") String namePrefix,
                          @Param("phone") String phone,
                          Pageable pageable);
}
