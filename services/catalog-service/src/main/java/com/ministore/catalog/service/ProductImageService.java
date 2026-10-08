package com.ministore.catalog.service;

import com.ministore.catalog.domain.ProductImage;
import com.ministore.catalog.domain.Product;
import com.ministore.catalog.repository.ProductImageRepository;
import com.ministore.catalog.repository.ProductRepository;
import com.ministore.catalog.repository.ProductVariantRepository;
import com.ministore.common.exception.BadRequestException;
import com.ministore.common.exception.ResourceNotFoundException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.UUID;

@Service
public class ProductImageService {

    private static final Logger log = LoggerFactory.getLogger(ProductImageService.class);

    private final ProductRepository products;
    private final ProductVariantRepository variants;
    private final ProductImageRepository images;
    private final ImageStorageService storage;
    private final CatalogCacheEvictor cacheEvictor;

    public ProductImageService(ProductRepository products,
                               ProductVariantRepository variants,
                               ProductImageRepository images,
                               ImageStorageService storage,
                               CatalogCacheEvictor cacheEvictor) {
        this.products = products;
        this.variants = variants;
        this.images = images;
        this.storage = storage;
        this.cacheEvictor = cacheEvictor;
    }

    /**
     * The first image of a product becomes primary automatically — a product page
     * with no primary image has nothing to show in a listing.
     */
    @Transactional
    public UUID upload(UUID productId, UUID variantId, MultipartFile file,
                       String altText, int displayOrder) {
        Product product = requireProduct(productId);
        requireVariantBelongs(productId, variantId);

        List<ProductImage> existing = images.findByProductIdOrderByDisplayOrderAsc(productId);
        boolean primary = existing.isEmpty();

        String url = storage.store(file);

        ProductImage image = images.save(
            new ProductImage(productId, variantId, url, altText, displayOrder, primary));

        cacheEvictor.evictProduct(product.getSlug());

        log.info("Image {} uploaded for product {} (primary={})", image.getId(), productId, primary);
        return image.getId();
    }

    /**
     * uq_product_images_one_primary is a partial unique index, so the old primary
     * must be cleared and flushed before the new one is set — exactly the ordering
     * the default variant needs.
     */
    @Transactional
    public void makePrimary(UUID productId, UUID imageId) {
        Product product = requireProduct(productId);
        ProductImage target = requireImage(productId, imageId);

        if (target.isPrimary()) {
            return;
        }
        for (ProductImage image : images.findByProductIdOrderByDisplayOrderAsc(productId)) {
            if (image.isPrimary()) {
                image.makePrimary(false);
                images.saveAndFlush(image);
            }
        }
        target.makePrimary(true);

        cacheEvictor.evictProduct(product.getSlug());

        log.info("Image {} is now primary for product {}", imageId, productId);
    }

    @Transactional
    public void delete(UUID productId, UUID imageId) {
        Product product = requireProduct(productId);
        ProductImage image = requireImage(productId, imageId);

        String url = image.getUrl();
        boolean wasPrimary = image.isPrimary();
        images.delete(image);
        images.flush();

        // Deleting the primary leaves the product with none, and the partial unique
        // index permits zero — it only forbids two. Promote the next image by
        // display order so a product with images always has one to show.
        if (wasPrimary) {
            images.findByProductIdOrderByDisplayOrderAsc(productId).stream()
                .findFirst()
                .ifPresent(next -> {
                    next.makePrimary(true);
                    images.saveAndFlush(next);
                });
        }

        // After the row is gone. A failure here leaks a file; the reverse would
        // leave a row pointing at a file that no longer exists.
        storage.delete(url);

        cacheEvictor.evictProduct(product.getSlug());

        log.info("Image {} deleted from product {}", imageId, productId);
    }

    private Product requireProduct(UUID productId) {
        return products.findById(productId)
            .orElseThrow(() -> new ResourceNotFoundException("Product", productId));
    }

    private void requireVariantBelongs(UUID productId, UUID variantId) {
        if (variantId == null) {
            return;
        }
        boolean belongs = variants.findById(variantId)
            .map(v -> v.getProductId().equals(productId))
            .orElse(false);
        if (!belongs) {
            throw new BadRequestException("VARIANT_NOT_IN_PRODUCT",
                "That variant does not belong to this product.");
        }
    }

    private ProductImage requireImage(UUID productId, UUID imageId) {
        ProductImage image = images.findById(imageId)
            .orElseThrow(() -> new ResourceNotFoundException("ProductImage", imageId));
        if (!image.getProductId().equals(productId)) {
            throw new ResourceNotFoundException("ProductImage", imageId);
        }
        return image;
    }
}
