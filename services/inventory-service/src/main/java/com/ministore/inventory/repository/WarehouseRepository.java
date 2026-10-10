package com.ministore.inventory.repository;

import com.ministore.inventory.domain.Warehouse;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface WarehouseRepository extends JpaRepository<Warehouse, UUID> {

    /** The DEFAULT warehouse is found by code, never by a hardcoded id. */
    Optional<Warehouse> findByCode(String code);
}
