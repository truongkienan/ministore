package com.ministore.catalog.repository;

import com.ministore.catalog.domain.Product;
import com.ministore.catalog.domain.ProductStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ProductRepository extends JpaRepository<Product, UUID> {

    boolean existsBySlug(String slug);

    boolean existsBySlugAndIdNot(String slug, UUID id);

    Optional<Product> findBySlug(String slug);

    List<Product> findByStatusOrderByNameAsc(ProductStatus status);
}
