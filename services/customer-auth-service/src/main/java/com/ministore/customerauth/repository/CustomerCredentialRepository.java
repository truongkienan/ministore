package com.ministore.customerauth.repository;

import com.ministore.customerauth.domain.CustomerCredential;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface CustomerCredentialRepository extends JpaRepository<CustomerCredential, UUID> {

    Optional<CustomerCredential> findByEmail(String email);

    Optional<CustomerCredential> findByCustomerId(UUID customerId);

    boolean existsByEmail(String email);
}
