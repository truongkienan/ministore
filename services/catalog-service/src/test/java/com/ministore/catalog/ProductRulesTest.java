package com.ministore.catalog;

import com.ministore.catalog.domain.ProductStatus;
import com.ministore.catalog.service.ProductService;
import com.ministore.catalog.web.dto.CreateProductRequest;
import com.ministore.catalog.web.dto.ProductResponse;
import com.ministore.catalog.web.dto.UpdateProductRequest;
import com.ministore.catalog.web.dto.VariantRequest;
import com.ministore.catalog.web.dto.VariantResponse;
import com.ministore.common.exception.BadRequestException;
import com.ministore.common.exception.ConflictException;
import com.ministore.common.exception.ResourceNotFoundException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ProductRulesTest extends AbstractIntegrationTest {

    @Autowired
    ProductService products;

    private static VariantRequest variant(String sku, String price, String currency, Boolean isDefault) {
        return new VariantRequest(sku, sku, new BigDecimal(price), currency, null, null, isDefault);
    }

    private ProductResponse create(String slug, VariantRequest... variants) {
        return products.create(new CreateProductRequest(
            slug, slug, null, "kg", List.of(variants)));
    }

    @Test
    void aProductIsCreatedAsDraftWithItsVariants() {
        ProductResponse product = create("carrot",
            variant("C-1KG", "45000", "VND", true),
            variant("C-500G", "25000", "VND", null));

        assertThat(product.status()).isEqualTo("DRAFT");
        assertThat(product.variants()).extracting(VariantResponse::sku)
            .containsExactlyInAnyOrder("C-1KG", "C-500G");
    }

    /** The TASK-064 defect: insertable=false meant Hibernate never read it back. */
    @Test
    void averageRatingIsZeroNotNullOnCreate() {
        ProductResponse product = create("rated", variant("R-1", "1000", "VND", null));

        assertThat(product.averageRating()).isNotNull();
        assertThat(product.averageRating()).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(product.reviewCount()).isZero();
    }

    @Test
    void aSingleVariantBecomesTheDefault() {
        ProductResponse product = create("solo", variant("S-1", "1000", "VND", null));
        assertThat(product.variants().get(0).isDefault()).isTrue();
    }

    @Test
    void variantsOfOneProductMustShareACurrency() {
        assertThatThrownBy(() -> create("mixed",
            variant("M-1", "1000", "VND", null),
            variant("M-2", "2", "USD", null)))
            .isInstanceOf(BadRequestException.class)
            .extracting(e -> ((BadRequestException) e).code())
            .isEqualTo("MIXED_CURRENCY");
    }

    @Test
    void onlyOneVariantMayBeDefault() {
        assertThatThrownBy(() -> create("twodefaults",
            variant("D-1", "1000", "VND", true),
            variant("D-2", "2000", "VND", true)))
            .isInstanceOf(BadRequestException.class)
            .extracting(e -> ((BadRequestException) e).code())
            .isEqualTo("MULTIPLE_DEFAULT_VARIANTS");
    }

    @Test
    void aSkuCannotRepeatWithinOneRequest() {
        assertThatThrownBy(() -> create("dupsku",
            variant("SAME", "1000", "VND", null),
            variant("SAME", "2000", "VND", null)))
            .isInstanceOf(BadRequestException.class)
            .extracting(e -> ((BadRequestException) e).code())
            .isEqualTo("DUPLICATE_SKU");
    }

    @Test
    void aSkuCannotRepeatAcrossProducts() {
        create("first", variant("SHARED", "1000", "VND", null));

        assertThatThrownBy(() -> create("second", variant("SHARED", "2000", "VND", null)))
            .isInstanceOf(ConflictException.class)
            .extracting(e -> ((ConflictException) e).code())
            .isEqualTo("SKU_TAKEN");
    }

    @Test
    void anUnknownUnitIsRejected() {
        assertThatThrownBy(() -> products.create(new CreateProductRequest(
            "Crated", "crated", null, "crate",
            List.of(variant("X-1", "1000", "VND", null)))))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    /**
     * Atomicity. SKU_TAKEN is thrown AFTER products.save, so without a rollback the
     * failed create would leave an orphan product row and an orphan outbox event.
     */
    @Test
    void aFailedCreateLeavesNeitherProductNorEvent() {
        create("original", variant("ONLY", "1000", "VND", null));

        assertThatThrownBy(() -> create("doomed", variant("ONLY", "9", "VND", null)))
            .isInstanceOf(ConflictException.class);

        Integer productRows = jdbc.queryForObject(
            "SELECT count(*) FROM products WHERE slug = 'doomed'", Integer.class);
        Integer eventRows = jdbc.queryForObject(
            "SELECT count(*) FROM outbox_events WHERE payload->>'slug' = 'doomed'", Integer.class);

        assertThat(productRows).isZero();
        assertThat(eventRows).isZero();
    }

    @Test
    void currencyCannotChangeOnAVariant() {
        ProductResponse product = create("priced", variant("P-1", "1000", "VND", null));
        var variantId = product.variants().get(0).id();

        assertThatThrownBy(() -> products.updateVariant(product.id(), variantId,
            variant("P-1", "1000", "USD", null)))
            .isInstanceOf(BadRequestException.class)
            .extracting(e -> ((BadRequestException) e).code())
            .isEqualTo("CURRENCY_IMMUTABLE");
    }

    /**
     * uq_product_variants_one_default permits zero and forbids two, so promoting a
     * new default must clear the old one and flush before writing the new.
     */
    @Test
    void promotingANewDefaultClearsTheOldOne() {
        ProductResponse product = create("promote", variant("A", "1000", "VND", true));

        products.addVariant(product.id(), variant("B", "2000", "VND", true));

        Integer defaults = jdbc.queryForObject(
            "SELECT count(*) FROM product_variants WHERE is_default", Integer.class);
        String defaultSku = jdbc.queryForObject(
            "SELECT sku FROM product_variants WHERE is_default", String.class);

        assertThat(defaults).isEqualTo(1);
        assertThat(defaultSku).isEqualTo("B");
    }

    /** TASK-064 chose archive over delete so order and inventory references survive. */
    @Test
    void deleteArchivesAndKeepsTheVariants() {
        ProductResponse product = create("archiveme",
            variant("AR-1", "1000", "VND", true),
            variant("AR-2", "2000", "VND", null));

        products.archive(product.id());

        String status = jdbc.queryForObject(
            "SELECT status FROM products WHERE id = ?", String.class, product.id());
        Integer variants = jdbc.queryForObject(
            "SELECT count(*) FROM product_variants WHERE product_id = ?", Integer.class, product.id());

        assertThat(status).isEqualTo(ProductStatus.ARCHIVED.name());
        assertThat(variants).isEqualTo(2);
    }

    @Test
    void publishAndUnpublishRoundTrip() {
        ProductResponse product = create("toggle", variant("T-1", "1000", "VND", null));

        assertThat(products.changeStatus(product.id(), ProductStatus.ACTIVE).status())
            .isEqualTo("ACTIVE");
        assertThat(products.changeStatus(product.id(), ProductStatus.DRAFT).status())
            .isEqualTo("DRAFT");
    }

    @Test
    void renamingTheSlugIsRejectedIfTaken() {
        create("alpha", variant("AL-1", "1000", "VND", null));
        ProductResponse beta = create("beta", variant("BE-1", "1000", "VND", null));

        assertThatThrownBy(() -> products.update(beta.id(),
            new UpdateProductRequest("Beta", "alpha", null, "kg")))
            .isInstanceOf(ConflictException.class)
            .extracting(e -> ((ConflictException) e).code())
            .isEqualTo("PRODUCT_SLUG_TAKEN");
    }
}
