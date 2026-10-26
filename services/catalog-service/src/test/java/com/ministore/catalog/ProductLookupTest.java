package com.ministore.catalog;

import com.ministore.catalog.domain.ProductImage;
import com.ministore.catalog.domain.ProductStatus;
import com.ministore.catalog.grpc.GetVariantsRequest;
import com.ministore.catalog.grpc.GetVariantsResponse;
import com.ministore.catalog.grpc.VariantDetail;
import com.ministore.catalog.repository.ProductImageRepository;
import com.ministore.catalog.service.ProductLookupGrpcService;
import com.ministore.catalog.service.ProductService;
import com.ministore.catalog.web.dto.CreateProductRequest;
import com.ministore.catalog.web.dto.ProductResponse;
import com.ministore.catalog.web.dto.VariantRequest;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.test.context.support.WithMockUser;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The gRPC lookup, which had no test until TASK-085 added images to it.
 *
 * Called directly rather than over a channel: the batching and the image
 * selection are the behaviour worth pinning, and a real channel would only add
 * plumbing between the test and the thing being tested. @WithMockUser supplies
 * the product:read authority the @PreAuthorize requires, which incidentally
 * proves that annotation is live.
 */
@WithMockUser(authorities = "product:read")
class ProductLookupTest extends AbstractIntegrationTest {

    @Autowired ProductLookupGrpcService lookup;
    @Autowired ProductService products;
    @Autowired ProductImageRepository images;

    /**
     * The trap this test exists for. product_images.is_primary is UNIQUE per
     * PRODUCT, so a variant-specific image is never flagged primary — an
     * implementation that filtered on is_primary would ignore variant images
     * entirely and silently show the product shot on every line.
     */
    @Test
    void aVariantsOwnImageWinsOverTheProductsPrimary() {
        ProductResponse product = activeProduct("carrot", "C-1KG");
        UUID variantId = product.variants().get(0).id();

        images.save(new ProductImage(product.id(), null,
            "https://img.test/product-primary.jpg", "The product", 0, true));
        images.save(new ProductImage(product.id(), variantId,
            "https://img.test/variant.jpg", "The 1kg bag", 0, false));

        VariantDetail detail = lookupOne(variantId);

        assertThat(detail.getImageUrl()).isEqualTo("https://img.test/variant.jpg");
        assertThat(detail.getImageAlt()).isEqualTo("The 1kg bag");
    }

    @Test
    void theProductsPrimaryIsUsedWhenTheVariantHasNoImageOfItsOwn() {
        ProductResponse product = activeProduct("onion", "O-1KG");
        UUID variantId = product.variants().get(0).id();

        images.save(new ProductImage(product.id(), null,
            "https://img.test/product-primary.jpg", "The product", 0, true));

        VariantDetail detail = lookupOne(variantId);

        assertThat(detail.getImageUrl()).isEqualTo("https://img.test/product-primary.jpg");
        assertThat(detail.getImageAlt()).isEqualTo("The product");
    }

    /**
     * proto3 has no null, so absent means the default empty string. Not an
     * error: the storefront shows a placeholder, and failing a cart render over
     * a missing thumbnail would be absurd.
     */
    @Test
    void noImageAtAllLeavesBothFieldsEmpty() {
        ProductResponse product = activeProduct("plain", "P-1KG");

        VariantDetail detail = lookupOne(product.variants().get(0).id());

        assertThat(detail.getImageUrl()).isEmpty();
        assertThat(detail.getImageAlt()).isEmpty();
    }

    /**
     * A variant image is never primary, so display_order is the only ordering
     * available. The repository query orders ascending and the collector keeps
     * the first — this is what proves the merge function kept the right one
     * rather than the last seen.
     */
    @Test
    void theLowestDisplayOrderWinsAmongSeveralVariantImages() {
        ProductResponse product = activeProduct("multi", "M-1KG");
        UUID variantId = product.variants().get(0).id();

        images.save(new ProductImage(product.id(), variantId,
            "https://img.test/third.jpg", "third", 3, false));
        images.save(new ProductImage(product.id(), variantId,
            "https://img.test/first.jpg", "first", 1, false));
        images.save(new ProductImage(product.id(), variantId,
            "https://img.test/second.jpg", "second", 2, false));

        assertThat(lookupOne(variantId).getImageUrl())
            .isEqualTo("https://img.test/first.jpg");
    }

    /**
     * The property that made this edge gRPC in the first place: one call for a
     * whole cart. Two products, each with its own primary and one with a variant
     * override, all resolved in a single request — which is what catches a map
     * keyed by the wrong id.
     */
    @Test
    void imagesResolveCorrectlyAcrossSeveralProductsInOneCall() {
        ProductResponse first = activeProduct("beet", "B-1KG");
        ProductResponse second = activeProduct("leek", "L-1KG");

        UUID firstVariant = first.variants().get(0).id();
        UUID secondVariant = second.variants().get(0).id();

        images.save(new ProductImage(first.id(), null,
            "https://img.test/beet.jpg", "beet", 0, true));
        images.save(new ProductImage(second.id(), null,
            "https://img.test/leek.jpg", "leek", 0, true));
        images.save(new ProductImage(second.id(), secondVariant,
            "https://img.test/leek-1kg.jpg", "leek 1kg", 0, false));

        Map<String, VariantDetail> byId = lookup(firstVariant, secondVariant).stream()
            .collect(Collectors.toMap(VariantDetail::getVariantId, Function.identity()));

        assertThat(byId.get(firstVariant.toString()).getImageUrl())
            .isEqualTo("https://img.test/beet.jpg");
        assertThat(byId.get(secondVariant.toString()).getImageUrl())
            .isEqualTo("https://img.test/leek-1kg.jpg");
    }

    @Test
    void anUnknownVariantComesBackAsMissingRatherThanAsAnError() {
        UUID absent = UUID.randomUUID();

        GetVariantsResponse response = call(absent.toString());

        assertThat(response.getVariantsList()).isEmpty();
        assertThat(response.getMissingVariantIdsList()).containsExactly(absent.toString());
    }

    /** A malformed id fails its own line, not the whole cart. */
    @Test
    void aMalformedIdIsReportedAsMissingAndTheRestStillResolve() {
        ProductResponse product = activeProduct("mixed", "X-1KG");
        UUID variantId = product.variants().get(0).id();

        GetVariantsResponse response = call("not-a-uuid", variantId.toString());

        assertThat(response.getVariantsList()).hasSize(1);
        assertThat(response.getMissingVariantIdsList()).containsExactly("not-a-uuid");
    }

    @Test
    void aDraftProductIsReturnedButNotPurchasable() {
        // create() leaves it DRAFT; this one is deliberately not activated.
        ProductResponse product = products.create(new CreateProductRequest(
            "draft", "draft", null, "kg",
            List.of(new VariantRequest("D-1KG", "D-1KG", new BigDecimal("1000"),
                "VND", null, null, true))));

        assertThat(lookupOne(product.variants().get(0).id()).getPurchasable()).isFalse();
    }

    /**
     * The @PreAuthorize TASK-197 Stage 2 added. Proven here against the service
     * directly; the wire-level PERMISSION_DENIED is recorded in v7.9.
     */
    @Test
    @WithMockUser(authorities = "category:read")
    void aCallerWithoutProductReadIsRefused() {
        assertThatThrownBy(() -> call(UUID.randomUUID().toString()))
            .isInstanceOf(AccessDeniedException.class);
    }

    // --- helpers ---

    private ProductResponse activeProduct(String slug, String sku) {
        ProductResponse created = products.create(new CreateProductRequest(
            slug, slug, null, "kg",
            List.of(new VariantRequest(sku, sku, new BigDecimal("10000"),
                "VND", null, null, true))));

        products.changeStatus(created.id(), ProductStatus.ACTIVE);
        return created;
    }

    private VariantDetail lookupOne(UUID variantId) {
        List<VariantDetail> found = lookup(variantId);
        assertThat(found).hasSize(1);
        return found.get(0);
    }

    private List<VariantDetail> lookup(UUID... variantIds) {
        return call(java.util.Arrays.stream(variantIds).map(UUID::toString)
            .toArray(String[]::new)).getVariantsList();
    }

    /** Captures the single onNext, which is all a unary call produces. */
    private GetVariantsResponse call(String... variantIds) {
        AtomicReference<GetVariantsResponse> captured = new AtomicReference<>();

        lookup.getVariants(
            GetVariantsRequest.newBuilder().addAllVariantIds(List.of(variantIds)).build(),
            new StreamObserver<>() {
                @Override public void onNext(GetVariantsResponse value) {
                    captured.set(value);
                }
                @Override public void onError(Throwable t) {
                    throw new AssertionError("gRPC call failed", t);
                }
                @Override public void onCompleted() {
                }
            });

        return captured.get();
    }
}
