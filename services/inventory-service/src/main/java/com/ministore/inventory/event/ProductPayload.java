package com.ministore.inventory.event;

import java.util.List;
import java.util.UUID;

/**
 * Shared by ProductCreated and ProductUpdated — kafka-events.md defines them as
 * the same shape plus changedFields, and the full current state is always sent
 * so a consumer that missed earlier events converges without a callback.
 */
public record ProductPayload(
    UUID productId,
    List<String> changedFields,
    String name,
    String slug,
    String unitCode,
    String status,
    List<VariantPayload> variants
) {
}
