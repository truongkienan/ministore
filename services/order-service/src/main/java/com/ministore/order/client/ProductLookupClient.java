package com.ministore.order.client;

import com.ministore.catalog.grpc.GetVariantsRequest;
import com.ministore.catalog.grpc.GetVariantsResponse;
import com.ministore.catalog.grpc.ProductLookupGrpc;
import com.ministore.common.exception.UpstreamUnavailableException;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * The authoritative price and product detail for checkout, TASK-091.
 *
 * This is the only source of money on the order. product_lookup.proto carries
 * sku, product_name, variant_name, unit_code and price precisely so order_items
 * can snapshot all five here — its own comment says so.
 *
 * Any failure becomes 503. Not a judgement call: service-communication.md
 * already commits to it, giving cart-service a 503 on this same edge because
 * "order-service snapshots price at checkout — so a stale or absent price means
 * showing one number and charging another". The same reasoning applies with more
 * force one hop later, where the number is not displayed but charged.
 */
@Component
public class ProductLookupClient {

    private static final Logger log = LoggerFactory.getLogger(ProductLookupClient.class);

    /**
     * A customer is waiting mid-checkout, so this fails fast rather than holding
     * the request thread. Checkout makes four upstream calls; they share one
     * limit so the worst case stays easy to reason about.
     */
    private static final Duration TIMEOUT = Duration.ofSeconds(3);

    private final ProductLookupGrpc.ProductLookupBlockingStub stub;

    public ProductLookupClient(ProductLookupGrpc.ProductLookupBlockingStub stub) {
        this.stub = stub;
    }

    public GetVariantsResponse getVariants(Collection<String> variantIds) {
        if (variantIds.isEmpty()) {
            // An empty cart cannot be checked out, and the caller rejects it
            // before this point. Guarded anyway so this never sends an empty
            // batch that catalog would have to interpret.
            return GetVariantsResponse.getDefaultInstance();
        }

        GetVariantsRequest request = GetVariantsRequest.newBuilder()
            .addAllVariantIds(List.copyOf(variantIds))
            .build();

        try {
            return stub
                .withDeadlineAfter(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)
                .getVariants(request);

        } catch (StatusRuntimeException ex) {
            Status.Code code = ex.getStatus().getCode();

            if (code == Status.Code.UNAUTHENTICATED || code == Status.Code.PERMISSION_DENIED) {
                // Not transient and not the shopper's problem: either our token
                // is being rejected or the registry's scopes are wrong. Logged
                // loudly because retrying will never fix it.
                log.error("catalog refused order-service's service token ({}). Check that "
                    + "service_clients holds product:read for order-service and that catalog "
                    + "accepts the ministore-internal audience. {}", code, ex.getStatus());
            } else {
                log.error("ProductLookup.getVariants failed ({}): {}", code, ex.getStatus());
            }

            throw new UpstreamUnavailableException(
                "Pricing is unavailable; please try again shortly.");
        }
    }
}
