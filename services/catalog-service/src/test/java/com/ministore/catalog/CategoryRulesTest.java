package com.ministore.catalog;

import com.ministore.catalog.service.CategoryService;
import com.ministore.catalog.service.ProductService;
import com.ministore.catalog.web.dto.CategoryResponse;
import com.ministore.catalog.web.dto.CategoryTreeNode;
import com.ministore.catalog.web.dto.CreateCategoryRequest;
import com.ministore.catalog.web.dto.CreateProductRequest;
import com.ministore.catalog.web.dto.ProductResponse;
import com.ministore.catalog.web.dto.UpdateCategoryRequest;
import com.ministore.catalog.web.dto.VariantRequest;
import com.ministore.common.exception.BadRequestException;
import com.ministore.common.exception.ConflictException;
import com.ministore.common.exception.ResourceNotFoundException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CategoryRulesTest extends AbstractIntegrationTest {

    @Autowired
    CategoryService categories;

    @Autowired
    ProductService products;

    private CategoryResponse category(String name, String slug, UUID parentId) {
        return categories.create(new CreateCategoryRequest(name, slug, null, parentId, 1, null));
    }

    @Test
    void treeNestsToArbitraryDepth() {
        CategoryResponse root = category("Fresh Food", "fresh-food", null);
        CategoryResponse mid = category("Vegetables", "vegetables", root.id());
        category("Leafy Greens", "leafy-greens", mid.id());

        List<CategoryTreeNode> tree = categories.tree();

        assertThat(tree).hasSize(1);
        assertThat(tree.get(0).children()).hasSize(1);
        assertThat(tree.get(0).children().get(0).children())
            .extracting(CategoryTreeNode::slug)
            .containsExactly("leafy-greens");
    }

    @Test
    void aCategoryCannotBeItsOwnParent() {
        CategoryResponse one = category("One", "one", null);

        assertThatThrownBy(() -> categories.update(one.id(),
            new UpdateCategoryRequest("One", "one", null, one.id(), 1, true)))
            .isInstanceOf(BadRequestException.class)
            .extracting(e -> ((BadRequestException) e).code())
            .isEqualTo("CATEGORY_CYCLE");
    }

    /**
     * The case ck_categories_not_own_parent cannot express: a CHECK constraint sees
     * only its own row, so the database would accept this and orphan the subtree.
     */
    @Test
    void aCategoryCannotMoveBeneathItsOwnDescendant() {
        CategoryResponse root = category("Root", "root", null);
        CategoryResponse child = category("Child", "child", root.id());
        CategoryResponse grandchild = category("Grandchild", "grandchild", child.id());

        assertThatThrownBy(() -> categories.update(root.id(),
            new UpdateCategoryRequest("Root", "root", null, grandchild.id(), 1, true)))
            .isInstanceOf(BadRequestException.class)
            .extracting(e -> ((BadRequestException) e).code())
            .isEqualTo("CATEGORY_CYCLE");
    }

    @Test
    void slugsAreUnique() {
        category("First", "taken", null);

        assertThatThrownBy(() -> category("Second", "taken", null))
            .isInstanceOf(ConflictException.class)
            .extracting(e -> ((ConflictException) e).code())
            .isEqualTo("CATEGORY_SLUG_TAKEN");
    }

    @Test
    void anUnknownParentIsRejected() {
        assertThatThrownBy(() -> category("Orphan", "orphan", UUID.randomUUID()))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void aCategoryWithChildrenCannotBeDeleted() {
        CategoryResponse parent = category("Parent", "parent", null);
        category("Child", "child", parent.id());

        assertThatThrownBy(() -> categories.delete(parent.id()))
            .isInstanceOf(ConflictException.class)
            .extracting(e -> ((ConflictException) e).code())
            .isEqualTo("CATEGORY_HAS_CHILDREN");
    }

    /**
     * CATEGORY_IN_USE never fired during manual verification, because products and
     * categories were always tested separately. This is its first real exercise.
     */
    @Test
    void aCategoryWithProductsCannotBeDeleted() {
        CategoryResponse assigned = category("Assigned", "assigned", null);

        ProductResponse product = products.create(new CreateProductRequest(
            "Carrot", "carrot", null, "kg",
            List.of(new VariantRequest("C-1", null, new BigDecimal("1000"), "VND",
                null, null, null))));
        products.setCategories(product.id(), List.of(assigned.id()));

        assertThatThrownBy(() -> categories.delete(assigned.id()))
            .isInstanceOf(ConflictException.class)
            .extracting(e -> ((ConflictException) e).code())
            .isEqualTo("CATEGORY_IN_USE");
    }

    @Test
    void aLeafCategoryDeletes() {
        CategoryResponse leaf = category("Leaf", "leaf", null);
        categories.delete(leaf.id());

        assertThat(categories.tree()).isEmpty();
    }
}
