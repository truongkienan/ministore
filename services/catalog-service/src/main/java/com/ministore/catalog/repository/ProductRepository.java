package com.ministore.catalog.repository;

import com.ministore.catalog.domain.Category;
import com.ministore.catalog.domain.Product;
import com.ministore.catalog.domain.ProductStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ProductRepository extends JpaRepository<Product, UUID> {

    boolean existsBySlug(String slug);

    boolean existsBySlugAndIdNot(String slug, UUID id);

    Optional<Product> findBySlug(String slug);

    List<Product> findByStatusOrderByNameAsc(ProductStatus status);

    Optional<Product> findBySlugAndStatus(String slug, ProductStatus status);

    /** Categories this product belongs to, for the detail page's breadcrumb. */
    @Query(value = """
        SELECT c.* FROM categories c
        JOIN product_categories pc ON pc.category_id = c.id
        WHERE pc.product_id = :productId AND c.is_active
        ORDER BY c.display_order, c.name
        """, nativeQuery = true)
    List<Category> findCategoriesOf(@Param("productId") UUID productId);

    /**
     * Mirrors RoleService's clear-then-grant for role permissions. Native because
     * product_categories has no entity — it is a pure join table with a composite
     * key and nothing but a timestamp of its own.
     */
    @Modifying
    @Query(value = "DELETE FROM product_categories WHERE product_id = :productId",
        nativeQuery = true)
    void clearCategories(@Param("productId") UUID productId);

    @Modifying
    @Query(value = """
        INSERT INTO product_categories (product_id, category_id) VALUES (:productId, :categoryId)
        """, nativeQuery = true)
    void assignCategory(@Param("productId") UUID productId, @Param("categoryId") UUID categoryId);

    @Query(value = "SELECT category_id FROM product_categories WHERE product_id = :productId",
        nativeQuery = true)
    List<UUID> findCategoryIdsOf(@Param("productId") UUID productId);

    /**
     * The shop page. Joins the DEFAULT variant, because that is the price the card
     * shows — filtering on "any variant in range" would return products whose
     * displayed price sits outside the range the shopper asked for.
     *
     * categoryIds arrives as a PostgreSQL array literal ('{uuid,uuid}') rather than
     * an IN list, because Spring Data cannot expand an empty collection and the
     * unfiltered case needs one. filterByCategory short-circuits it entirely.
     *
     * Sorting is done with CASE rather than string concatenation: the sort value
     * reaches the database as a bound parameter, so it can never be SQL.
     */
    @Query(value = """
        SELECT p.* FROM products p
        JOIN product_variants v ON v.product_id = p.id AND v.is_default
        WHERE p.status = 'ACTIVE'
          AND (:currency IS NULL OR v.currency = CAST(:currency AS bpchar))
          AND (CAST(:minPrice AS numeric) IS NULL OR v.price >= CAST(:minPrice AS numeric))
          AND (CAST(:maxPrice AS numeric) IS NULL OR v.price <= CAST(:maxPrice AS numeric))
          AND (:q IS NULL OR p.search_vector @@
                 websearch_to_tsquery('simple', immutable_unaccent(:q)))
          AND (:filterByCategory = FALSE OR EXISTS (
                SELECT 1 FROM product_categories pc
                WHERE pc.product_id = p.id
                  AND pc.category_id = ANY(CAST(:categoryIds AS uuid[]))))
        ORDER BY
          CASE WHEN :sort = 'relevance' THEN
            ts_rank(p.search_vector, websearch_to_tsquery('simple', immutable_unaccent(:q)))
          END DESC,
          CASE WHEN :sort = 'price_asc'  THEN v.price END ASC,
          CASE WHEN :sort = 'price_desc' THEN v.price END DESC,
          CASE WHEN :sort = 'newest'     THEN p.created_at END DESC,
          p.name ASC
        """,
        countQuery = """
        SELECT count(*) FROM products p
        JOIN product_variants v ON v.product_id = p.id AND v.is_default
        WHERE p.status = 'ACTIVE'
          AND (:currency IS NULL OR v.currency = CAST(:currency AS bpchar))
          AND (CAST(:minPrice AS numeric) IS NULL OR v.price >= CAST(:minPrice AS numeric))
          AND (CAST(:maxPrice AS numeric) IS NULL OR v.price <= CAST(:maxPrice AS numeric))
          AND (:q IS NULL OR p.search_vector @@
                 websearch_to_tsquery('simple', immutable_unaccent(:q)))
          AND (:filterByCategory = FALSE OR EXISTS (
                SELECT 1 FROM product_categories pc
                WHERE pc.product_id = p.id
                  AND pc.category_id = ANY(CAST(:categoryIds AS uuid[]))))
        """,
        nativeQuery = true)
    Page<Product> browse(@Param("currency") String currency,
                         @Param("minPrice") BigDecimal minPrice,
                         @Param("maxPrice") BigDecimal maxPrice,
                         @Param("q") String q,
                         @Param("filterByCategory") boolean filterByCategory,
                         @Param("categoryIds") String categoryIds,
                         @Param("sort") String sort,
                         Pageable pageable);
}
