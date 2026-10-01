package com.ministore.catalog.repository;

import com.ministore.catalog.domain.Category;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface CategoryRepository extends JpaRepository<Category, UUID> {

    boolean existsBySlug(String slug);

    boolean existsBySlugAndIdNot(String slug, UUID id);

    boolean existsByParentId(UUID parentId);

    /**
     * True when candidateParentId sits anywhere below categoryId in the tree, so
     * making it the parent would close a loop.
     *
     * Walks upward from the candidate to the root and asks whether categoryId is
     * among the ancestors. One query regardless of depth — the alternative is
     * loading parents one at a time, which is an N+1 that also never terminates
     * if the data is already cyclic.
     *
     * ck_categories_not_own_parent covers only the A -> A case; this covers
     * A -> B -> A and longer.
     */
    @Query(value = """
        WITH RECURSIVE ancestors AS (
            SELECT id, parent_id FROM categories WHERE id = :candidateParentId
          UNION ALL
            SELECT c.id, c.parent_id FROM categories c
            JOIN ancestors a ON c.id = a.parent_id
        )
        SELECT EXISTS (SELECT 1 FROM ancestors WHERE id = :categoryId)
        """, nativeQuery = true)
    boolean wouldCreateCycle(@Param("categoryId") UUID categoryId,
                             @Param("candidateParentId") UUID candidateParentId);

    /** Every row, ordered so the service can assemble the tree in one pass. */
    @Query("SELECT c FROM Category c ORDER BY c.displayOrder ASC, c.name ASC")
    List<Category> findAllOrdered();

    /**
     * Products still assigned to this category. product_categories.category_id is
     * ON DELETE RESTRICT, so the database would refuse the delete anyway — this
     * turns a generic 409 CONSTRAINT_VIOLATION into one naming the reason.
     * Native because catalog-service maps no entity for the join table yet.
     */
    @Query(value = "SELECT count(*) FROM product_categories WHERE category_id = :id",
        nativeQuery = true)
    long countProductAssignments(@Param("id") UUID id);

    /** Active categories only — the storefront must not show a hidden branch. */
    @Query("SELECT c FROM Category c WHERE c.active = true ORDER BY c.displayOrder ASC, c.name ASC")
    List<Category> findActiveOrdered();

    /**
     * A category and every category beneath it, at any depth. Walks downward from
     * the given slug, which is what makes "Fresh Food" include "Leafy Greens".
     *
     * Native because JPQL has no WITH RECURSIVE. Stage 2's listing filter uses it.
     */
    @Query(value = """
        WITH RECURSIVE subtree AS (
            SELECT id FROM categories WHERE slug = :slug AND is_active
          UNION ALL
            SELECT c.id FROM categories c
            JOIN subtree s ON c.parent_id = s.id
            WHERE c.is_active
        )
        SELECT id FROM subtree
        """, nativeQuery = true)
    List<UUID> findSubtreeIdsBySlug(@Param("slug") String slug);
}
