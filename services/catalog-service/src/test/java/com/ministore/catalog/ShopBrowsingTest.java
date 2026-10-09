package com.ministore.catalog;

import com.ministore.catalog.domain.ProductStatus;
import com.ministore.catalog.service.CategoryService;
import com.ministore.catalog.service.ProductService;
import com.ministore.catalog.web.dto.CategoryResponse;
import com.ministore.catalog.web.dto.CreateCategoryRequest;
import com.ministore.catalog.web.dto.CreateProductRequest;
import com.ministore.catalog.web.dto.ProductResponse;
import com.ministore.catalog.web.dto.VariantRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The storefront endpoints, driven through the HTTP layer rather than the service,
 * because the things most likely to break here are routing, parameter binding and
 * the security rule that keeps unpublished products invisible.
 *
 * No authentication anywhere: /api/v1/shop/** is public by design, since a guest
 * browses before any account exists.
 */
@AutoConfigureMockMvc
class ShopBrowsingTest extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;

    @Autowired
    ProductService products;

    @Autowired
    CategoryService categories;

    private UUID vegetables;

    @BeforeEach
    void catalogue() {
        CategoryResponse root = categories.create(
            new CreateCategoryRequest("Fresh Food", "fresh-food", null, null, 1, null));
        CategoryResponse veg = categories.create(
            new CreateCategoryRequest("Rau củ", "rau-cu", null, root.id(), 1, null));
        vegetables = veg.id();

        publish("Cà rốt Đà Lạt", "ca-rot", "45000", veg.id());
        publish("Rau muống", "rau-muong", "15000", veg.id());

        // Never published: must not appear anywhere on the storefront.
        products.create(new CreateProductRequest("Bí mật", "bi-mat", null, "kg",
            List.of(new VariantRequest("SECRET-1", null, new BigDecimal("1000"),
                "VND", null, null, null))));
    }

    private void publish(String name, String slug, String price, UUID categoryId) {
        ProductResponse product = products.create(new CreateProductRequest(
            name, slug, name, "kg",
            List.of(new VariantRequest(slug.toUpperCase(), null, new BigDecimal(price),
                "VND", null, null, null))));
        products.setCategories(product.id(), List.of(categoryId));
        products.changeStatus(product.id(), ProductStatus.ACTIVE);
    }

    @Test
    void browsingIsPublicAndShowsOnlyActiveProducts() throws Exception {
        mvc.perform(get("/api/v1/shop/products"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totalElements").value(2))
            .andExpect(jsonPath("$.content[*].slug",
                org.hamcrest.Matchers.not(org.hamcrest.Matchers.hasItem("bi-mat"))));
    }

    @Test
    void anUnpublishedProductIs404NotForbidden() throws Exception {
        // 403 would confirm it exists. 404 reveals nothing.
        mvc.perform(get("/api/v1/shop/products/bi-mat"))
            .andExpect(status().isNotFound());
    }

    @Test
    void detailCarriesVariantsImagesAndCategories() throws Exception {
        mvc.perform(get("/api/v1/shop/products/ca-rot"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.name").value("Cà rốt Đà Lạt"))
            .andExpect(jsonPath("$.variants", org.hamcrest.Matchers.hasSize(1)))
            .andExpect(jsonPath("$.images", org.hamcrest.Matchers.hasSize(0)))
            .andExpect(jsonPath("$.categories[0].slug").value("rau-cu"))
            .andExpect(jsonPath("$.status").doesNotExist());
    }

    /** Clicking the root category must include products filed under its children. */
    @Test
    void theCategoryFilterRollsUpToDescendants() throws Exception {
        mvc.perform(get("/api/v1/shop/products").param("category", "fresh-food"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totalElements").value(2));

        mvc.perform(get("/api/v1/shop/products").param("category", "rau-cu"))
            .andExpect(jsonPath("$.totalElements").value(2));

        mvc.perform(get("/api/v1/shop/products").param("category", "no-such-category"))
            .andExpect(jsonPath("$.totalElements").value(0));
    }

    @Test
    void thePriceFilterUsesTheDefaultVariant() throws Exception {
        mvc.perform(get("/api/v1/shop/products")
                .param("minPrice", "20000").param("maxPrice", "50000"))
            .andExpect(jsonPath("$.totalElements").value(1))
            .andExpect(jsonPath("$.content[0].slug").value("ca-rot"));
    }

    /** The whole point of TASK-066's unaccent migration. */
    @Test
    void searchMatchesWithoutDiacritics() throws Exception {
        mvc.perform(get("/api/v1/shop/products").param("q", "ca rot"))
            .andExpect(jsonPath("$.totalElements").value(1))
            .andExpect(jsonPath("$.content[0].slug").value("ca-rot"));

        mvc.perform(get("/api/v1/shop/products").param("q", "cà rốt"))
            .andExpect(jsonPath("$.totalElements").value(1));
    }

    /** websearch_to_tsquery accepts anything; to_tsquery would 500 on this. */
    @Test
    void malformedSearchInputDoesNotFail() throws Exception {
        mvc.perform(get("/api/v1/shop/products").param("q", "rau & | ("))
            .andExpect(status().isOk());
    }

    @Test
    void sortAndPageAreValidated() throws Exception {
        mvc.perform(get("/api/v1/shop/products").param("sort", "cheapest"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("UNKNOWN_SORT"));

        mvc.perform(get("/api/v1/shop/products")
                .param("minPrice", "500").param("maxPrice", "100"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_PRICE_RANGE"));

        mvc.perform(get("/api/v1/shop/products").param("sort", "relevance"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("RELEVANCE_NEEDS_QUERY"));
    }

    @Test
    void pagingReportsCorrectTotals() throws Exception {
        mvc.perform(get("/api/v1/shop/products").param("size", "1").param("page", "0"))
            .andExpect(jsonPath("$.totalElements").value(2))
            .andExpect(jsonPath("$.totalPages").value(2))
            .andExpect(jsonPath("$.first").value(true))
            .andExpect(jsonPath("$.last").value(false));

        mvc.perform(get("/api/v1/shop/products").param("size", "100"))
            .andExpect(jsonPath("$.size").value(48));
    }

    @Test
    void theCategoryTreeExcludesInactiveBranches() throws Exception {
        categories.create(new CreateCategoryRequest(
            "Hidden", "hidden", null, null, 9, false));

        mvc.perform(get("/api/v1/shop/categories"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[*].slug",
                org.hamcrest.Matchers.not(org.hamcrest.Matchers.hasItem("hidden"))));
    }

    @Test
    void adminEndpointsStillRequireAToken() throws Exception {
        mvc.perform(get("/api/v1/admin/products")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/admin/categories")).andExpect(status().isUnauthorized());
    }
}
