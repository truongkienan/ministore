package com.ministore.customerauth.repository;

import com.ministore.customerauth.domain.CustomerCredential;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface CustomerCredentialRepository extends JpaRepository<CustomerCredential, UUID> {

    /**
     * CAST(... AS citext) is mandatory. JDBC sends a String as varchar, and citext
     * defines only an implicit citext -> varchar cast, so a derived query compares
     * varchar to varchar — case-sensitively. Without this a customer who registered
     * as Alice@example.com cannot log in as alice@example.com. Change Log v3.3.
     */
    @Query(value = "SELECT * FROM customer_credentials WHERE email = CAST(:email AS citext)",
        nativeQuery = true)
    Optional<CustomerCredential> findByEmail(@Param("email") String email);

    Optional<CustomerCredential> findByCustomerId(UUID customerId);

    @Query(value = "SELECT count(*) > 0 FROM customer_credentials WHERE email = CAST(:email AS citext)",
        nativeQuery = true)
    boolean existsByEmail(@Param("email") String email);
}
