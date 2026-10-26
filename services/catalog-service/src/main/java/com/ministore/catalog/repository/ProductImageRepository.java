package com.ministore.catalog.repository;

import com.ministore.catalog.domain.ProductImage;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface ProductImageRepository extends JpaRepository<ProductImage, UUID> {

    List<ProductImage> findByProductIdOrderByDisplayOrderAsc(UUID productId);

    List<ProductImage> findByVariantId(UUID variantId);

    List<ProductImage> findByProductIdInAndPrimaryTrue(List<UUID> productIds);

    /**
     * Batched variant-level images, TASK-085.
     *
     * findByVariantId exists but is per-variant, and the gRPC lookup handles a
     * whole cart at once — calling it per line would reintroduce the N+1 that
     * made this edge worth optimising. Ordered so the caller can take the first
     * per variant without sorting.
     */
    List<ProductImage> findByVariantIdInOrderByDisplayOrderAsc(List<UUID> variantIds);
}
