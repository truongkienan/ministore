package com.ministore.catalog.service;

import com.ministore.catalog.domain.Category;
import com.ministore.catalog.repository.CategoryRepository;
import com.ministore.catalog.web.dto.CategoryResponse;
import com.ministore.catalog.web.dto.CategoryTreeNode;
import com.ministore.catalog.web.dto.CreateCategoryRequest;
import com.ministore.catalog.web.dto.UpdateCategoryRequest;
import com.ministore.common.exception.BadRequestException;
import com.ministore.common.exception.ConflictException;
import com.ministore.common.exception.ResourceNotFoundException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class CategoryService {

    private static final Logger log = LoggerFactory.getLogger(CategoryService.class);

    private final CategoryRepository categories;
    private final CatalogCacheEvictor cacheEvictor;

    public CategoryService(CategoryRepository categories,
                           CatalogCacheEvictor cacheEvictor) {
        this.categories = categories;
        this.cacheEvictor = cacheEvictor;
    }

    @Transactional
    public CategoryResponse create(CreateCategoryRequest request) {
        requireSlugFree(request.slug(), null);

        Category category = categories.save(new Category(
            request.name(),
            request.slug(),
            request.description(),
            requireParentExists(request.parentId()),
            request.displayOrder(),
            request.active() == null || request.active()));

        cacheEvictor.evictCategoryTree();

        log.info("Category {} created as {}", request.slug(), category.getId());
        return CategoryResponse.from(category);
    }

    /**
     * One query, assembled in memory. The alternative — recursing into the
     * database per level — is a query per node on a tree the dashboard renders
     * whole anyway.
     */
    @Transactional(readOnly = true)
    public List<CategoryTreeNode> tree() {
        Map<UUID, List<Category>> byParent = new LinkedHashMap<>();
        for (Category category : categories.findAllOrdered()) {
            byParent.computeIfAbsent(category.getParentId(), key -> new ArrayList<>())
                .add(category);
        }
        return childrenOf(byParent, null);
    }

    @Transactional
    public CategoryResponse update(UUID id, UpdateCategoryRequest request) {
        Category category = find(id);

        requireSlugFree(request.slug(), id);
        requireNoCycle(id, request.parentId());

        category.rename(request.name());
        category.reslug(request.slug());
        category.describe(request.description());
        category.moveTo(requireParentExists(request.parentId()));
        category.reorder(request.displayOrder());
        category.setActive(request.active());

        cacheEvictor.evictCategoryTree();

        log.info("Category {} updated", id);
        return CategoryResponse.from(category);
    }

    @Transactional
    public void delete(UUID id) {
        Category category = find(id);

        if (categories.existsByParentId(id)) {
            throw new ConflictException("CATEGORY_HAS_CHILDREN",
                "This category has subcategories. Move or delete them first.");
        }

        long assigned = categories.countProductAssignments(id);
        if (assigned > 0) {
            throw new ConflictException("CATEGORY_IN_USE",
                assigned + " product(s) are still assigned to this category.");
        }

        categories.delete(category);

        cacheEvictor.evictCategoryTree();

        log.info("Category {} deleted", id);
    }

    /**
     * ck_categories_not_own_parent catches A -> A at the database, but a CHECK
     * constraint cannot see other rows, so A -> B -> A gets here. The recursive
     * walk climbs from the proposed parent to the root and refuses if this
     * category is already an ancestor of it.
     */
    private void requireNoCycle(UUID id, UUID parentId) {
        if (parentId == null) {
            return;
        }
        if (parentId.equals(id)) {
            throw new BadRequestException("CATEGORY_CYCLE",
                "A category cannot be its own parent.");
        }
        if (categories.wouldCreateCycle(id, parentId)) {
            throw new BadRequestException("CATEGORY_CYCLE",
                "That category sits below this one. Moving it there would create a loop.");
        }
    }

    private UUID requireParentExists(UUID parentId) {
        if (parentId != null && !categories.existsById(parentId)) {
            throw new ResourceNotFoundException("Category", parentId);
        }
        return parentId;
    }

    private void requireSlugFree(String slug, UUID excludingId) {
        boolean taken = excludingId == null
            ? categories.existsBySlug(slug)
            : categories.existsBySlugAndIdNot(slug, excludingId);

        if (taken) {
            throw new ConflictException("CATEGORY_SLUG_TAKEN",
                "A category with slug " + slug + " already exists.");
        }
    }

    private List<CategoryTreeNode> childrenOf(Map<UUID, List<Category>> byParent, UUID parentId) {
        List<Category> level = byParent.get(parentId);
        if (level == null) {
            return List.of();
        }

        List<CategoryTreeNode> nodes = new ArrayList<>(level.size());
        for (Category category : level) {
            nodes.add(new CategoryTreeNode(
                category.getId(),
                category.getName(),
                category.getSlug(),
                category.getDescription(),
                category.getDisplayOrder(),
                category.isActive(),
                childrenOf(byParent, category.getId())));
        }
        return nodes;
    }

    private Category find(UUID id) {
        return categories.findById(id)
            .orElseThrow(() -> new ResourceNotFoundException("Category", id));
    }
}
