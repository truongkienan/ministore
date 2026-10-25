package com.ministore.internalidentity.repository;

import com.ministore.internalidentity.domain.ServiceClient;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ServiceClientRepository extends JpaRepository<ServiceClient, String> {
}
