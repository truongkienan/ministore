package com.ministore.cart.client;

import com.ministore.inventory.grpc.CheckAvailabilityRequest;
import com.ministore.inventory.grpc.CheckAvailabilityResponse;
import com.ministore.inventory.grpc.LineAvailability;
import com.ministore.inventory.grpc.RequestedLine;
import com.ministore.inventory.grpc.StockCheckGrpc;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import com.ministore.common.client.TransientRetry;
import java.util.EnumSet;
import java.util.Set;

/**
 * Stock availability per cart line, TASK-085.
 *
 * Unlike ProductLookupClient this DEGRADES rather than failing, and the
 * difference is deliberate. A cart without prices is unusable — the shopper
 * cannot decide anything, so catalog being unreachable is a 503. A cart without
 * stock warnings is complete and correct; the warning is advisory, and stock is
 * enforced at checkout regardless. Failing the whole page for a missing advisory
 * would trade a working cart for no cart.
 *
 * So every failure here returns an empty map, and the caller renders those lines
 * as "availability unknown" rather than as "out of stock" — asserting a fact we
 * do not have would be worse than admitting we lack it.
 */
@Component
public class StockCheckClient {

    private static final Logger log = LoggerFactory.getLogger(StockCheckClient.class);

    /**
     * Shorter than catalog's 3s. This call cannot fail the page, so holding the
     * request thread for it is pure cost — a slow inventory should degrade fast
     * rather than make every cart render wait.
     */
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

    private static final Duration TIMEOUT = Duration.ofSeconds(2);

    private final StockCheckGrpc.StockCheckBlockingStub stub;

    public StockCheckClient(StockCheckGrpc.StockCheckBlockingStub stub) {
        this.stub = stub;
    }

    /**
     * Availability keyed by variant id. An empty map means "could not ask",
     * never "nothing is available" — the caller must distinguish the two.
     */
    public Map<String, LineAvailability> check(Map<String, Integer> quantitiesByVariantId) {
        if (quantitiesByVariantId.isEmpty()) {
            return Map.of();
        }

        CheckAvailabilityRequest.Builder request = CheckAvailabilityRequest.newBuilder();
        quantitiesByVariantId.forEach((variantId, quantity) -> request.addLines(
            RequestedLine.newBuilder()
                .setVariantId(variantId)
                .setQuantity(quantity)
                .build()));

        try {
            CheckAvailabilityRequest built = request.build();
            CheckAvailabilityResponse response = TransientRetry.once(
                "StockCheck.checkAvailability", StockCheckClient::isTransient,
                () -> stub
                    .withDeadlineAfter(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)
                    .checkAvailability(built));

            Map<String, LineAvailability> byVariantId = new LinkedHashMap<>();
            for (LineAvailability line : response.getLinesList()) {
                byVariantId.put(line.getVariantId(), line);
            }
            return byVariantId;

        } catch (StatusRuntimeException ex) {
            Status.Code code = ex.getStatus().getCode();

            if (code == Status.Code.UNAUTHENTICATED || code == Status.Code.PERMISSION_DENIED) {
                // An operator error, not a transient one: either the token is
                // rejected or cart-service's registry scopes lack inventory:read.
                // Logged at ERROR because no retry fixes it — but the shopper
                // still gets their cart, just without stock warnings.
                log.error("inventory refused cart-service's service token ({}). Check that "
                        + "service_clients holds inventory:read for cart-service. {}",
                    code, ex.getStatus());
            } else {
                log.warn("Stock check unavailable ({}), rendering the cart without "
                    + "availability: {}", code, ex.getStatus());
            }

            // Degrade, do not throw. See the class comment.
            return Map.of();
        } catch (RuntimeException ex) {
            // Not redundant with the catch above. The token is fetched INSIDE
            // BearerTokenAuthenticationInterceptor, so a ServiceTokenClient
            // failure arrives as UpstreamUnavailableException rather than as a
            // gRPC status — and would escape a StatusRuntimeException-only
            // catch, turning this advisory check into a 503 and defeating the
            // entire point of the class.
            //
            // In production that is masked, because ProductLookupClient needs
            // the same token and fails first, where a 503 IS correct. Relying on
            // that ordering would be an accident, not a design.
            log.warn("Stock check unavailable ({}), rendering the cart without "
                + "availability: {}", ex.getClass().getSimpleName(), ex.getMessage());
            return Map.of();
        }
    }
}
