package com.ministore.catalog.service;

import com.ministore.catalog.domain.Product;
import com.ministore.catalog.domain.ProductStatus;
import com.ministore.catalog.domain.ProductVariant;
import com.ministore.catalog.grpc.GetVariantsRequest;
import com.ministore.catalog.grpc.GetVariantsResponse;
import com.ministore.catalog.grpc.ProductLookupGrpc;
import com.ministore.catalog.grpc.VariantDetail;
import com.ministore.catalog.repository.ProductRepository;
import com.ministore.catalog.repository.ProductVariantRepository;
import io.grpc.stub.StreamObserver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.grpc.server.service.GrpcService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import com.ministore.catalog.domain.ProductImage;
import com.ministore.catalog.repository.ProductImageRepository;

import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The cart-service edge from service-communication.md: price and product detail,
 * called on every cart render, where the customer is waiting.
 *
 * Two batch queries regardless of cart size — variants by id, then their products
 * by id. Looking each up in turn would be an N+1 on exactly the path this edge
 * exists to keep fast.
 *
 * Unknown and unparseable ids come back in missing_variant_ids rather than as an
 * error. A cart can hold a variant whose product was archived, and failing the
 * whole call would stop the customer seeing the lines that are still valid.
 */
@GrpcService
public class ProductLookupGrpcService extends ProductLookupGrpc.ProductLookupImplBase {

    private static final Logger log = LoggerFactory.getLogger(ProductLookupGrpcService.class);

    private final ProductVariantRepository variants;
    private final ProductRepository products;
    private final ProductImageRepository images;

    public ProductLookupGrpcService(ProductVariantRepository variants,
                                    ProductRepository products,
                                    ProductImageRepository images) {
        this.variants = variants;
        this.products = products;
        this.images = images;
    }

    /**
     * Requires the product:read scope, TASK-197 Stage 2.
     *
     * Authentication alone used to be enough here, which meant any holder of a
     * valid internal token could call this. Now the service_clients registry's
     * scopes are enforced rather than decorative: cart-service holds
     * {product:read} and nothing else, so a future gRPC method added to this
     * server is closed to it by default instead of silently open.
     *
     * A dashboard access token does NOT satisfy this, because its authorities
     * come from `perms` and not `scope`. That is intended — this edge exists for
     * services, and no dashboard caller uses gRPC.
     */
    @Override
    @PreAuthorize("hasAuthority('product:read')")
    @Transactional(readOnly = true)
    public void getVariants(GetVariantsRequest request,
                            StreamObserver<GetVariantsResponse> responseObserver) {

        GetVariantsResponse.Builder response = GetVariantsResponse.newBuilder();

        Set<UUID> ids = new LinkedHashSet<>();
        for (String raw : request.getVariantIdsList()) {
            try {
                ids.add(UUID.fromString(raw));
            } catch (IllegalArgumentException ex) {
                // A malformed id is the caller's bug, not a reason to fail the cart.
                response.addMissingVariantIds(raw);
            }
        }

        if (!ids.isEmpty()) {
            List<ProductVariant> found = variants.findAllById(ids);

            List<UUID> productIds = found.stream()
                .map(ProductVariant::getProductId).distinct().toList();

            Map<UUID, Product> byProductId = products.findAllById(productIds)
                .stream()
                .collect(Collectors.toMap(Product::getId, Function.identity()));

            // Four batch queries for any cart size, never one per line. A
            // variant's own image wins; the product's primary is the fallback.
            // product_images.variant_id is nullable precisely to allow both, and
            // is_primary is unique per PRODUCT, so a variant image is never
            // flagged primary and is chosen by display_order instead.
            Map<UUID, ProductImage> byVariantId = images
                .findByVariantIdInOrderByDisplayOrderAsc(
                    found.stream().map(ProductVariant::getId).toList())
                .stream()
                // Ordered ascending, so the first per variant is the lowest
                // display_order. mergeFunction keeps it rather than overwriting.
                .collect(Collectors.toMap(ProductImage::getVariantId,
                    Function.identity(), (first, later) -> first));

            Map<UUID, ProductImage> primaryByProductId = images
                .findByProductIdInAndPrimaryTrue(productIds)
                .stream()
                .collect(Collectors.toMap(ProductImage::getProductId,
                    Function.identity(), (first, later) -> first));

            Set<UUID> resolved = new LinkedHashSet<>();
            List<VariantDetail> details = new ArrayList<>(found.size());

            for (ProductVariant variant : found) {
                Product product = byProductId.get(variant.getProductId());
                if (product == null) {
                    continue;
                }
                ProductImage image = byVariantId.get(variant.getId());
                if (image == null) {
                    image = primaryByProductId.get(product.getId());
                }
                resolved.add(variant.getId());
                details.add(toDetail(variant, product, image));
            }

            response.addAllVariants(details);
            ids.stream()
                .filter(id -> !resolved.contains(id))
                .forEach(id -> response.addMissingVariantIds(id.toString()));
        }

        log.debug("gRPC GetVariants: {} requested, {} found, {} missing",
            request.getVariantIdsCount(),
            response.getVariantsCount(),
            response.getMissingVariantIdsCount());

        responseObserver.onNext(response.build());
        responseObserver.onCompleted();
    }

    private VariantDetail toDetail(ProductVariant variant, Product product, ProductImage image) {
        VariantDetail.Builder detail = VariantDetail.newBuilder()
            .setVariantId(variant.getId().toString())
            .setProductId(product.getId().toString())
            .setProductSlug(product.getSlug())
            .setSku(variant.getSku())
            .setProductName(product.getName())
            .setUnitCode(product.getUnitCode())
            // Scale 4, matching the column and the Kafka payloads, so the same
            // price never appears as both "48000" and "48000.0000".
            .setPrice(variant.getPrice().setScale(4, RoundingMode.HALF_UP).toPlainString())
            .setPurchasable(product.getStatus() == ProductStatus.ACTIVE);

        // proto3 has no null: setX(null) throws. Absent strings stay as the
        // default empty string, which is what a consumer reads as "not set".
        if (variant.getName() != null) {
            detail.setVariantName(variant.getName());
        }
        if (variant.getCurrency() != null) {
            detail.setCurrency(variant.getCurrency().trim());
        }

        // A product with no image at all leaves both empty. Not an error — the
        // storefront shows a placeholder, and failing a cart render over a
        // missing thumbnail would be absurd.
        if (image != null) {
            if (image.getUrl() != null) {
                detail.setImageUrl(image.getUrl());
            }
            if (image.getAltText() != null) {
                detail.setImageAlt(image.getAltText());
            }
        }
        return detail.build();
    }
}
