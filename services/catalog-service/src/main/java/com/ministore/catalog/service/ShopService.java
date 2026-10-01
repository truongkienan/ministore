package com.ministore.catalog.service;

import com.ministore.catalog.domain.Product;
import com.ministore.catalog.domain.ProductImage;
import com.ministore.catalog.domain.ProductStatus;
import com.ministore.catalog.domain.ProductVariant;
import com.ministore.catalog.repository.CategoryRepository;
import com.ministore.catalog.repository.ProductImageRepository;
import com.ministore.catalog.repository.ProductRepository;
import com.ministore.catalog.repository.ProductVariantRepository;
import com.ministore.catalog.web.dto.CategoryRefResponse;
import com.ministore.catalog.web.dto.CategoryTreeNode;
import com.ministore.catalog.web.dto.ImageResponse;
import com.ministore.catalog.web.dto.PageResponse;
import com.ministore.catalog.web.dto.ShopProductCardResponse;
import com.ministore.catalog.web.dto.ShopProductResponse;
import com.ministore.catalog.web.dto.VariantResponse;
import com.ministore.common.exception.BadRequestException;
import com.ministore.common.exception.ResourceNotFoundException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Everything a guest can see. Separate from ProductService and CategoryService so
 * the storefront's rules live in one place: ACTIVE products only, active
 * categories only, and no field that exists for the dashboard's benefit.
 */
@Service
public class ShopService {

    private final ProductRepository products;
    private final ProductVariantRepository variants;
    private final ProductImageRepository images;
    private final CategoryRepository categories;

    public ShopService(ProductRepository products,
                       ProductVariantRepository variants,
                       ProductImageRepository images,
                       CategoryRepository categories) {
        this.products = products;
        this.variants = variants;
        this.images = images;
        this.categories = categories;
    }

    /** Active-only tree for the storefront nav. The admin tree shows inactive too. */
    @Transactional(readOnly = true)
    public List<CategoryTreeNode> categoryTree() {
        Map<UUID, List<com.ministore.catalog.domain.Category>> byParent = new LinkedHashMap<>();
        for (var category : categories.findActiveOrdered()) {
            byParent.computeIfAbsent(category.getParentId(), key -> new ArrayList<>())
                .add(category);
        }
        return childrenOf(byParent, null);
    }

    /**
     * Lookup is by slug AND status in one query, so an unpublished product is a
     * 404 rather than a 403 — the storefront should not reveal that it exists.
     */
    @Transactional(readOnly = true)
    public ShopProductResponse detail(String slug) {
        Product product = products.findBySlugAndStatus(slug, ProductStatus.ACTIVE)
            .orElseThrow(() -> new ResourceNotFoundException("Product", slug));

        return ShopProductResponse.of(
            product,
            variants.findByProductIdOrderBySkuAsc(product.getId()).stream()
                .map(VariantResponse::from).toList(),
            images.findByProductIdOrderByDisplayOrderAsc(product.getId()).stream()
                .map(ImageResponse::from).toList(),
            products.findCategoriesOf(product.getId()).stream()
                .map(CategoryRefResponse::from).toList());
    }

    private List<CategoryTreeNode> childrenOf(
        Map<UUID, List<com.ministore.catalog.domain.Category>> byParent, UUID parentId) {

        List<com.ministore.catalog.domain.Category> level = byParent.get(parentId);
        if (level == null) {
            return List.of();
        }
        List<CategoryTreeNode> nodes = new ArrayList<>(level.size());
        for (var category : level) {
            nodes.add(new CategoryTreeNode(
                category.getId(), category.getName(), category.getSlug(),
                category.getDescription(), category.getDisplayOrder(), category.isActive(),
                childrenOf(byParent, category.getId())));
        }
        return nodes;
    }

    private static final Set<String> SORTS = Set.of("name", "price_asc", "price_desc", "newest");
    private static final int MAX_SIZE = 48;

    @Transactional(readOnly = true)
    public PageResponse<ShopProductCardResponse> browse(String categorySlug,
                                                        BigDecimal minPrice,
                                                        BigDecimal maxPrice,
                                                        String currency,
                                                        String sort,
                                                        int page,
                                                        int size) {
        if (!SORTS.contains(sort)) {
            throw new BadRequestException("UNKNOWN_SORT",
                "sort must be one of " + SORTS + ".");
        }
        if (minPrice != null && maxPrice != null && minPrice.compareTo(maxPrice) > 0) {
            throw new BadRequestException("INVALID_PRICE_RANGE",
                "minPrice must not exceed maxPrice.");
        }

        int pageSize = Math.min(Math.max(size, 1), MAX_SIZE);
        int pageNumber = Math.max(page, 0);

        boolean filterByCategory = categorySlug != null && !categorySlug.isBlank();
        List<UUID> categoryIds = filterByCategory
            ? categories.findSubtreeIdsBySlug(categorySlug)
            : List.of();

        // An unknown or inactive category slug resolves to no ids. Returning an
        // empty page is right — the category genuinely has nothing visible.
        if (filterByCategory && categoryIds.isEmpty()) {
            return PageResponse.of(List.of(), pageNumber, pageSize, 0);
        }

        Page<Product> found = products.browse(
            currency, minPrice, maxPrice, filterByCategory, toArrayLiteral(categoryIds), sort,
            PageRequest.of(pageNumber, pageSize));

        return PageResponse.of(toCards(found.getContent()),
            pageNumber, pageSize, found.getTotalElements());
    }

    private List<ShopProductCardResponse> toCards(List<Product> page) {
        if (page.isEmpty()) {
            return List.of();
        }
        List<UUID> ids = page.stream().map(Product::getId).toList();

        Map<UUID, ProductVariant> defaults = variants
            .findByProductIdInAndDefaultVariantTrue(ids).stream()
            .collect(Collectors.toMap(ProductVariant::getProductId, v -> v, (a, b) -> a));

        Map<UUID, ProductImage> primaries = images
            .findByProductIdInAndPrimaryTrue(ids).stream()
            .collect(Collectors.toMap(ProductImage::getProductId, i -> i, (a, b) -> a));

        return page.stream().map(product -> {
            ProductVariant variant = defaults.get(product.getId());
            ProductImage image = primaries.get(product.getId());
            BigDecimal price = variant == null ? null : variant.getPrice();
            BigDecimal compareAt = variant == null ? null : variant.getCompareAtPrice();

            return new ShopProductCardResponse(
                product.getId(), product.getName(), product.getSlug(), product.getUnitCode(),
                price,
                variant == null || variant.getCurrency() == null
                    ? null : variant.getCurrency().trim(),
                compareAt,
                ShopProductCardResponse.discountOf(price, compareAt),
                image == null ? null : image.getUrl(),
                product.getAverageRating(), product.getReviewCount());
        }).toList();
    }

    /** PostgreSQL array literal: {uuid,uuid}. Empty is {}. */
    private String toArrayLiteral(List<UUID> ids) {
        return ids.stream().map(UUID::toString)
            .collect(Collectors.joining(",", "{", "}"));
    }
}
