package com.ministore.catalog.event;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.ministore.catalog.domain.Product;
import com.ministore.catalog.domain.ProductVariant;

import java.util.List;
import java.util.UUID;

/**
 * Shared by ProductCreated and ProductUpdated, which kafka-events.md defines as
 * the same shape plus changedFields. NON_NULL omits changedFields entirely on a
 * create, matching the documented example rather than sending "changedFields":
 * null.
 *
 * The full current state is always sent, so a consumer that missed earlier events
 * converges without a callback — that is why changedFields is a hint for skipping
 * work, not a diff to apply.
 *
 * Jackson annotations are still com.fasterxml.jackson.annotation under Jackson 3;
 * only databind moved to tools.jackson.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ProductEventPayload(
    UUID productId,
    List<String> changedFields,
    String name,
    String slug,
    String unitCode,
    String status,
    List<VariantPayload> variants
) {
    public static ProductEventPayload created(Product product, List<ProductVariant> variants) {
        return of(product, variants, null);
    }

    public static ProductEventPayload updated(Product product, List<ProductVariant> variants,
                                              List<String> changedFields) {
        return of(product, variants, changedFields);
    }

    private static ProductEventPayload of(Product product, List<ProductVariant> variants,
                                          List<String> changedFields) {
        return new ProductEventPayload(
            product.getId(),
            changedFields,
            product.getName(),
            product.getSlug(),
            product.getUnitCode(),
            product.getStatus().name(),
            variants.stream().map(VariantPayload::from).toList());
    }
}
