package com.ministore.cart.client;

import com.ministore.common.exception.UpstreamUnavailableException;
import com.ministore.catalog.grpc.GetVariantsRequest;
import com.ministore.catalog.grpc.GetVariantsResponse;
import com.ministore.catalog.grpc.ProductLookupGrpc;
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
 * Price and product detail for cart rendering.
 *
 * The cart stores only variant_id and quantity — database-design.md's "never
 * price" rule — so every render needs this call. Batched for the same reason the
 * proto batches: one call per line would multiply the round trip that made this
 * edge gRPC in the first place.
 *
 * Any failure becomes 503, never a partial or stale answer. A cart shown with
 * stale prices is worse than one that fails: order-service snapshots price at
 * checkout, so a stale display price differs from what the shopper is charged.
 */
@Component
public class ProductLookupClient {

    private static final Logger log = LoggerFactory.getLogger(ProductLookupClient.class);

    /**
     * A customer is waiting on this call, so it fails fast rather than holding
     * the request thread. Shorter than ServiceTokenClient's 5s because this runs
     * on every render while a token fetch runs about once every ten minutes.
     */
    private static final Duration TIMEOUT = Duration.ofSeconds(3);

    private final ProductLookupGrpc.ProductLookupBlockingStub stub;

    public ProductLookupClient(ProductLookupGrpc.ProductLookupBlockingStub stub) {
        this.stub = stub;
    }

    public GetVariantsResponse getVariants(Collection<String> variantIds) {
        if (variantIds.isEmpty()) {
            // An empty cart is not a reason to call catalog at all.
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
                // Not transient and not the shopper's problem: either our token is
                // being rejected or cart-service's registry scopes are wrong.
                // Logged loudly because retrying will never fix it.
                log.error("catalog refused cart-service's service token ({}). Check that "
                    + "service_clients holds product:read for cart-service and that catalog "
                    + "accepts the ministore-internal audience. {}", code, ex.getStatus());
            } else {
                log.error("ProductLookup.getVariants failed ({}): {}", code, ex.getStatus());
            }

            throw new UpstreamUnavailableException(
                "Product information is unavailable; please try again shortly.");
        }
    }
}
