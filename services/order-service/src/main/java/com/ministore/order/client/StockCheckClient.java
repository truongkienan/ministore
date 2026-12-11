package com.ministore.order.client;

import com.ministore.common.exception.UpstreamUnavailableException;
import com.ministore.inventory.grpc.CheckAvailabilityRequest;
import com.ministore.inventory.grpc.CheckAvailabilityResponse;
import com.ministore.inventory.grpc.RequestedLine;
import com.ministore.inventory.grpc.StockCheckGrpc;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import com.ministore.common.client.TransientRetry;
import java.util.EnumSet;
import java.util.Set;

/**
 * Stock availability at checkout, TASK-091.
 *
 * THE OPPOSITE POLICY FROM cart-service's client of the same name, and that
 * difference is the point rather than an oversight.
 *
 * cart-service degrades: on failure its StockCheckClient returns an empty map,
 * the cart still renders, and every line reports `available: null` meaning
 * "could not ask". service-communication.md permits that explicitly — "a cart
 * without stock warnings is complete and correct. The warning is advisory;
 * stock is enforced at checkout regardless."
 *
 * That last clause is a promise about THIS class. Checkout is the enforcement
 * the cart's leniency is predicated on, so degrading here would retroactively
 * invalidate the cart's behaviour as well as its own: an order accepted without
 * a stock check can reserve nothing in TASK-076 and fails later, after the
 * customer believes they have bought something.
 *
 * So every failure becomes 503, and nothing is ever assumed available.
 */
@Component
public class StockCheckClient {

    private static final Logger log = LoggerFactory.getLogger(StockCheckClient.class);

    /**
     * The two gRPC statuses that may not recur - TASK-167. UNAVAILABLE is "could not reach it";
     * DEADLINE_EXCEEDED is "reached it and the answer was slow", which is what a cold JVM
     * produces and what TASK-166 actually measured on the first containerised cart write.
     *
     * Everything else is deliberately absent. UNAUTHENTICATED and PERMISSION_DENIED are a
     * configuration fault and the second answer is guaranteed to match the first; NOT_FOUND and
     * INVALID_ARGUMENT are business answers. Retrying any of them makes the shopper wait twice
     * as long for the same result.
     */
    private static final Set<Status.Code> TRANSIENT =
        EnumSet.of(Status.Code.UNAVAILABLE, Status.Code.DEADLINE_EXCEEDED);

    private static boolean isTransient(RuntimeException ex) {
        return ex instanceof StatusRuntimeException sre && TRANSIENT.contains(sre.getStatus().getCode());
    }

    private static final Duration TIMEOUT = Duration.ofSeconds(3);

    private final StockCheckGrpc.StockCheckBlockingStub stub;

    public StockCheckClient(StockCheckGrpc.StockCheckBlockingStub stub) {
        this.stub = stub;
    }

    /**
     * @param quantityByVariantId what the cart holds, variant id to quantity
     * @return availability per variant id, every requested id present
     */
    public Map<String, LineStock> checkAvailability(Map<String, Integer> quantityByVariantId) {
        if (quantityByVariantId.isEmpty()) {
            return Map.of();
        }

        List<RequestedLine> lines = quantityByVariantId.entrySet().stream()
            .map(entry -> RequestedLine.newBuilder()
                .setVariantId(entry.getKey())
                .setQuantity(entry.getValue())
                .build())
            .toList();

        CheckAvailabilityRequest request = CheckAvailabilityRequest.newBuilder()
            .addAllLines(lines)
            .build();

        try {
            CheckAvailabilityResponse response = TransientRetry.once(
                "StockCheck.checkAvailability", StockCheckClient::isTransient,
                () -> stub
                    .withDeadlineAfter(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)
                    .checkAvailability(request));

            // A LinkedHashMap-free collect is fine: the caller looks lines up by
            // id and never iterates for order.
            return response.getLinesList().stream()
                .collect(java.util.stream.Collectors.toMap(
                    com.ministore.inventory.grpc.LineAvailability::getVariantId,
                    line -> new LineStock(line.getAvailable(), line.getSufficient())));

        } catch (StatusRuntimeException ex) {
            Status.Code code = ex.getStatus().getCode();

            if (code == Status.Code.UNAUTHENTICATED || code == Status.Code.PERMISSION_DENIED) {
                log.error("inventory refused order-service's service token ({}). Check that "
                    + "service_clients holds inventory:read for order-service and that inventory "
                    + "accepts the ministore-internal audience. {}", code, ex.getStatus());
            } else {
                log.error("StockCheck.checkAvailability failed ({}): {}", code, ex.getStatus());
            }

            // 503, not an empty map. See the class comment: the cart is allowed
            // to shrug here only because checkout is not.
            throw new UpstreamUnavailableException(
                "Stock information is unavailable; please try again shortly.");
        }
    }

    /**
     * on_hand minus reserved, and whether it covers what was asked for. Neither
     * is nullable, unlike the cart's equivalent — if we could not ask, this
     * class throws rather than returning a value meaning "unknown".
     */
    public record LineStock(int available, boolean sufficient) {
    }
}
