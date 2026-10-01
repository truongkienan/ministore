package com.ministore.catalog.repository;

import com.ministore.catalog.domain.ProductVariant;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface ProductVariantRepository extends JpaRepository<ProductVariant, UUID> {

    List<ProductVariant> findByProductIdOrderBySkuAsc(UUID productId);

    boolean existsBySku(String sku);

    boolean existsBySkuAndIdNot(String sku, UUID id);

    void deleteByProductId(UUID productId);

    List<ProductVariant> findByProductIdInAndDefaultVariantTrue(List<UUID> productIds);
}
