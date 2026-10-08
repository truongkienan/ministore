package com.ministore.catalog.service;

import com.ministore.catalog.domain.Product;
import com.ministore.catalog.domain.ProductStatus;
import com.ministore.catalog.domain.ProductVariant;
import com.ministore.catalog.repository.CategoryRepository;
import com.ministore.catalog.repository.ProductImageRepository;
import com.ministore.catalog.repository.ProductRepository;
import com.ministore.catalog.repository.ProductVariantRepository;
import com.ministore.catalog.repository.UnitRepository;
import com.ministore.catalog.web.dto.CreateProductRequest;
import com.ministore.catalog.web.dto.ImageResponse;
import com.ministore.catalog.web.dto.ProductResponse;
import com.ministore.catalog.web.dto.ProductSummaryResponse;
import com.ministore.catalog.web.dto.UpdateProductRequest;
import com.ministore.catalog.web.dto.VariantRequest;
import com.ministore.catalog.web.dto.VariantResponse;
import com.ministore.common.exception.BadRequestException;
import com.ministore.common.exception.ConflictException;
import com.ministore.common.exception.ResourceNotFoundException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
public class ProductService {

    private static final Logger log = LoggerFactory.getLogger(ProductService.class);

    private final ProductRepository products;
    private final ProductVariantRepository variants;
    private final ProductImageRepository images;
    private final UnitRepository units;
    private final CategoryRepository categories;
    private final CatalogCacheEvictor cacheEvictor;
    private final ProductEventPublisher events;

    public ProductService(ProductRepository products,
                          ProductVariantRepository variants,
                          ProductImageRepository images,
                          UnitRepository units,
                          CategoryRepository categories,
                          CatalogCacheEvictor cacheEvictor,
                          ProductEventPublisher events) {
        this.products = products;
        this.variants = variants;
        this.images = images;
        this.units = units;
        this.categories = categories;
        this.cacheEvictor = cacheEvictor;
        this.events = events;
    }

    @Transactional
    public ProductResponse create(CreateProductRequest request) {
        requireSlugFree(request.slug(), null);
        requireUnitExists(request.unitCode());
        requireOneCurrency(request.variants());
        requireNoDuplicateSkusWithin(request.variants());

        Product product = products.save(new Product(
            request.name(), request.slug(), request.description(), request.unitCode()));

        int defaultIndex = resolveDefaultIndex(request.variants());

        for (int i = 0; i < request.variants().size(); i++) {
            VariantRequest v = request.variants().get(i);
            requireSkuFree(v.sku(), null);
            variants.save(new ProductVariant(
                product.getId(), v.sku(), v.name(), v.price(), v.currency(),
                v.compareAtPrice(), v.attributes(), i == defaultIndex));
        }

        // After the loop: the payload carries every variant, and the publisher reads
        // them back. Emitting earlier would send a product with no variants, which
        // inventory-service uses to create one inventories row per variant.
        events.productCreated(product);

        log.info("Product {} created as {} with {} variant(s)",
            request.slug(), product.getId(), request.variants().size());
        return detail(product.getId());
    }

    @Transactional(readOnly = true)
    public List<ProductSummaryResponse> list() {
        return products.findAll().stream()
            .map(ProductSummaryResponse::from)
            .toList();
    }

    @Transactional(readOnly = true)
    public ProductResponse detail(UUID id) {
        Product product = find(id);

        List<VariantResponse> variantResponses =
            variants.findByProductIdOrderBySkuAsc(id).stream()
                .map(VariantResponse::from)
                .toList();

        List<ImageResponse> imageResponses =
            images.findByProductIdOrderByDisplayOrderAsc(id).stream()
                .map(ImageResponse::from)
                .toList();

        return ProductResponse.of(product, variantResponses, imageResponses);
    }

    @Transactional
    public ProductResponse update(UUID id, UpdateProductRequest request) {
        Product product = find(id);
        String previousSlug = product.getSlug();

        requireSlugFree(request.slug(), id);
        requireUnitExists(request.unitCode());

        product.rename(request.name());
        product.reslug(request.slug());
        product.describe(request.description());
        product.measureIn(request.unitCode());

        cacheEvictor.evictProduct(previousSlug);
        cacheEvictor.evictProduct(request.slug());
        events.productUpdated(product, "name", "slug", "description", "unitCode");

        log.info("Product {} updated", id);
        return detail(id);
    }

    @Transactional
    public ProductResponse addVariant(UUID productId, VariantRequest request) {
        Product product = find(productId);
        requireSkuFree(request.sku(), null);

        List<ProductVariant> existing = variants.findByProductIdOrderBySkuAsc(productId);
        requireMatchingCurrency(existing, request.currency());

        boolean makeDefault = Boolean.TRUE.equals(request.isDefault());
        if (makeDefault) {
            clearCurrentDefault(existing);
        }

        variants.save(new ProductVariant(
            productId, request.sku(), request.name(), request.price(), request.currency(),
            request.compareAtPrice(), request.attributes(), makeDefault));

        cacheEvictor.evictProduct(product.getSlug());
        events.productUpdated(product, "variants");

        log.info("Variant {} added to product {}", request.sku(), productId);
        return detail(productId);
    }

    @Transactional
    public ProductResponse updateVariant(UUID productId, UUID variantId, VariantRequest request) {
        Product product = find(productId);

        ProductVariant variant = variants.findById(variantId)
            .orElseThrow(() -> new ResourceNotFoundException("ProductVariant", variantId));

        if (!variant.getProductId().equals(productId)) {
            throw new ResourceNotFoundException("ProductVariant", variantId);
        }

        if (!variant.getCurrency().trim().equals(request.currency())) {
            throw new BadRequestException("CURRENCY_IMMUTABLE",
                "A variant's currency cannot be changed. All variants of a product share one.");
        }

        if (Boolean.TRUE.equals(request.isDefault()) && !variant.isDefaultVariant()) {
            clearCurrentDefault(variants.findByProductIdOrderBySkuAsc(productId));
            variant.makeDefault(true);
        }

        variant.rename(request.name());
        variant.reprice(request.price(), request.compareAtPrice());
        variant.describeAs(request.attributes());

        cacheEvictor.evictProduct(product.getSlug());
        events.productUpdated(product, "variants");

        log.info("Variant {} of product {} updated", variantId, productId);
        return detail(productId);
    }

    @Transactional
    public ProductResponse changeStatus(UUID id, ProductStatus status) {
        Product product = find(id);
        product.changeStatus(status);
        cacheEvictor.evictProduct(product.getSlug());
        events.productUpdated(product, "status");
        log.info("Product {} status changed to {}", id, status);
        return detail(id);
    }

    /**
     * Archive rather than delete. ARCHIVED exists in ck_products_status and nothing
     * else would ever set it; more importantly order_items.variant_id and
     * inventories.variant_id hold these ids with no foreign key, so a real delete
     * leaves them dangling. Orders still display correctly because they snapshot
     * name, sku and price — but analytics joins would silently return nothing.
     */
    @Transactional
    public void archive(UUID id) {
        Product product = find(id);
        product.changeStatus(ProductStatus.ARCHIVED);
        cacheEvictor.evictProduct(product.getSlug());
        events.productUpdated(product, "status");
        log.info("Product {} archived", id);
    }

    /**
     * The partial unique index uq_product_variants_one_default allows one default
     * per product, so the old default must be cleared and flushed before the new
     * one is written — otherwise both rows are default for an instant and
     * PostgreSQL rejects the statement.
     */
    private void clearCurrentDefault(List<ProductVariant> existing) {
        for (ProductVariant v : existing) {
            if (v.isDefaultVariant()) {
                v.makeDefault(false);
                variants.saveAndFlush(v);
            }
        }
    }

    private int resolveDefaultIndex(List<VariantRequest> requested) {
        List<Integer> flagged = new ArrayList<>();
        for (int i = 0; i < requested.size(); i++) {
            if (Boolean.TRUE.equals(requested.get(i).isDefault())) {
                flagged.add(i);
            }
        }
        if (flagged.size() > 1) {
            throw new BadRequestException("MULTIPLE_DEFAULT_VARIANTS",
                "Exactly one variant may be the default.");
        }
        // None flagged and only one variant: it is the default by definition.
        return flagged.isEmpty() ? 0 : flagged.get(0);
    }

    private void requireOneCurrency(List<VariantRequest> requested) {
        Set<String> currencies = new LinkedHashSet<>();
        requested.forEach(v -> currencies.add(v.currency()));
        if (currencies.size() > 1) {
            throw new BadRequestException("MIXED_CURRENCY",
                "All variants of a product must share one currency, found " + currencies + ".");
        }
    }

    private void requireMatchingCurrency(List<ProductVariant> existing, String currency) {
        if (!existing.isEmpty() && !existing.get(0).getCurrency().trim().equals(currency)) {
            throw new BadRequestException("MIXED_CURRENCY",
                "This product is priced in " + existing.get(0).getCurrency().trim() + ".");
        }
    }

    private void requireNoDuplicateSkusWithin(List<VariantRequest> requested) {
        Set<String> seen = new LinkedHashSet<>();
        for (VariantRequest v : requested) {
            if (!seen.add(v.sku())) {
                throw new BadRequestException("DUPLICATE_SKU",
                    "SKU " + v.sku() + " appears more than once in this request.");
            }
        }
    }

    private void requireSkuFree(String sku, UUID excludingId) {
        boolean taken = excludingId == null
            ? variants.existsBySku(sku)
            : variants.existsBySkuAndIdNot(sku, excludingId);
        if (taken) {
            throw new ConflictException("SKU_TAKEN", "SKU " + sku + " already exists.");
        }
    }

    private void requireSlugFree(String slug, UUID excludingId) {
        boolean taken = excludingId == null
            ? products.existsBySlug(slug)
            : products.existsBySlugAndIdNot(slug, excludingId);
        if (taken) {
            throw new ConflictException("PRODUCT_SLUG_TAKEN",
                "A product with slug " + slug + " already exists.");
        }
    }

    private void requireUnitExists(String unitCode) {
        if (!units.existsById(unitCode)) {
            throw new ResourceNotFoundException("Unit", unitCode);
        }
    }

    private Product find(UUID id) {
        return products.findById(id)
            .orElseThrow(() -> new ResourceNotFoundException("Product", id));
    }

    /**
     * Full replace, like RoleService.setPermissions. Every id is checked first so a
     * partially-applied assignment is impossible: validate the whole set, then
     * clear, then write.
     */
    @Transactional
    public ProductResponse setCategories(UUID productId, List<UUID> categoryIds) {
        Product product = find(productId);

        Set<UUID> requested = new LinkedHashSet<>(
            categoryIds == null ? List.of() : categoryIds);

        for (UUID categoryId : requested) {
            if (!categories.existsById(categoryId)) {
                throw new ResourceNotFoundException("Category", categoryId);
            }
        }

        products.clearCategories(productId);
        requested.forEach(categoryId -> products.assignCategory(productId, categoryId));

        cacheEvictor.evictProduct(product.getSlug());

        log.info("Product {} assigned to {} categor(ies)", productId, requested.size());
        return detail(productId);
    }
}
