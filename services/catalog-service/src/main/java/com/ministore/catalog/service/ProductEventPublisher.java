package com.ministore.catalog.service;

import com.ministore.catalog.domain.OutboxEvent;
import com.ministore.catalog.domain.Product;
import com.ministore.catalog.domain.ProductVariant;
import com.ministore.catalog.event.ProductEventPayload;
import com.ministore.catalog.repository.OutboxEventRepository;
import com.ministore.catalog.repository.ProductVariantRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

/**
 * Writes the outbox row. Propagation.MANDATORY is the point: this must run inside
 * the caller's transaction, never its own. If it ever starts a separate one, the
 * event could commit while the product change rolls back — exactly the dual-write
 * failure the outbox exists to prevent. MANDATORY makes that a startup-time error
 * rather than a silent inconsistency, the same reasoning v3.7 applied to
 * AuditService.
 */
@Service
public class ProductEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(ProductEventPublisher.class);
    private static final String AGGREGATE = "Product";

    private final OutboxEventRepository outbox;
    private final ProductVariantRepository variants;
    private final ObjectMapper objectMapper;

    public ProductEventPublisher(OutboxEventRepository outbox,
                                 ProductVariantRepository variants,
                                 ObjectMapper objectMapper) {
        this.outbox = outbox;
        this.variants = variants;
        this.objectMapper = objectMapper;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void productCreated(Product product) {
        write("ProductCreated", product,
            ProductEventPayload.created(product, variantsOf(product)));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void productUpdated(Product product, String... changedFields) {
        write("ProductUpdated", product,
            ProductEventPayload.updated(product, variantsOf(product), List.of(changedFields)));
    }

    private void write(String eventType, Product product, ProductEventPayload payload) {
        outbox.save(new OutboxEvent(
            AGGREGATE,
            product.getId(),
            eventType,
            objectMapper.writeValueAsString(payload)));

        log.info("{} queued for product {}", eventType, product.getId());
    }

    private List<ProductVariant> variantsOf(Product product) {
        return variants.findByProductIdOrderBySkuAsc(product.getId());
    }
}
