package com.ministore.inventory;

import com.ministore.inventory.grpc.CheckAvailabilityRequest;
import com.ministore.inventory.grpc.CheckAvailabilityResponse;
import com.ministore.inventory.grpc.LineAvailability;
import com.ministore.inventory.grpc.RequestedLine;
import com.ministore.inventory.service.StockCheckGrpcService;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.test.context.support.WithMockUser;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The gRPC stock check, which had no test until TASK-085 made it require a scope.
 *
 * Called directly rather than over a channel: the authorization and the per-line
 * arithmetic are what matter, and a channel would only add plumbing between the
 * test and the behaviour. @WithMockUser supplies the authority the @PreAuthorize
 * requires.
 */
@WithMockUser(authorities = "inventory:read")
class StockCheckTest extends AbstractIntegrationTest {

    @Autowired StockCheckGrpcService stockCheck;

    /**
     * The negative case, and the reason this file exists. Without it a passing
     * call is equally consistent with the @PreAuthorize doing nothing — the same
     * reasoning that made the zero-scope wire probe worth running for catalog.
     */
    @Test
    @WithMockUser(authorities = "product:read")
    void aCallerWithoutInventoryReadIsRefused() {
        assertThatThrownBy(() -> check(UUID.randomUUID(), 1))
            .isInstanceOf(AccessDeniedException.class);
    }

    /**
     * A dashboard access token's authorities come from `perms`, a service token's
     * from `scope`, and the two are disjoint by construction. Neither grants the
     * other, so an authenticated caller holding nothing relevant is refused
     * rather than defaulting to allowed.
     */
    @Test
    @WithMockUser(authorities = {})
    void aCallerWithNoAuthoritiesAtAllIsRefused() {
        assertThatThrownBy(() -> check(UUID.randomUUID(), 1))
            .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void sufficientStockIsReportedPerLineAndInTheAggregate() {
        UUID variantId = seedStock(10);

        CheckAvailabilityResponse response = check(variantId, 4);

        assertThat(response.getAllAvailable()).isTrue();
        LineAvailability line = response.getLines(0);
        assertThat(line.getVariantId()).isEqualTo(variantId.toString());
        assertThat(line.getRequested()).isEqualTo(4);
        assertThat(line.getAvailable()).isEqualTo(10);
        assertThat(line.getSufficient()).isTrue();
    }

    @Test
    void insufficientStockFailsItsLineAndTheAggregate() {
        UUID variantId = seedStock(2);

        CheckAvailabilityResponse response = check(variantId, 5);

        assertThat(response.getAllAvailable()).isFalse();
        assertThat(response.getLines(0).getAvailable()).isEqualTo(2);
        assertThat(response.getLines(0).getSufficient()).isFalse();
    }

    /**
     * Zero available, not an error. inventory may simply not have consumed the
     * variant's ProductCreated event yet, and failing the whole check would turn
     * an eventual-consistency window into a broken cart.
     */
    @Test
    void aVariantWithNoStockRowIsZeroAvailableRatherThanAFailure() {
        CheckAvailabilityResponse response = check(UUID.randomUUID(), 1);

        assertThat(response.getLines(0).getAvailable()).isZero();
        assertThat(response.getLines(0).getSufficient()).isFalse();
        assertThat(response.getAllAvailable()).isFalse();
    }

    /** A malformed id fails its own line, never the whole request. */
    @Test
    void aMalformedIdResolvesToZeroAndTheOtherLinesStillAnswer() {
        UUID variantId = seedStock(7);

        CheckAvailabilityResponse response = call(
            RequestedLine.newBuilder().setVariantId("not-a-uuid").setQuantity(1).build(),
            RequestedLine.newBuilder().setVariantId(variantId.toString()).setQuantity(3).build());

        assertThat(response.getLinesCount()).isEqualTo(2);
        assertThat(response.getLines(0).getAvailable()).isZero();
        assertThat(response.getLines(0).getSufficient()).isFalse();
        assertThat(response.getLines(1).getAvailable()).isEqualTo(7);
        assertThat(response.getLines(1).getSufficient()).isTrue();

        // One bad line is enough to make the aggregate false, which is the whole
        // reason all_available is computed server-side rather than per caller.
        assertThat(response.getAllAvailable()).isFalse();
    }

    @Test
    void anEmptyRequestIsAvailableBecauseNothingWasAsked() {
        CheckAvailabilityResponse response = call();

        assertThat(response.getLinesCount()).isZero();
        assertThat(response.getAllAvailable()).isTrue();
    }

    // --- helpers ---

    private CheckAvailabilityResponse check(UUID variantId, int quantity) {
        return call(RequestedLine.newBuilder()
            .setVariantId(variantId.toString())
            .setQuantity(quantity)
            .build());
    }

    /** Captures the single onNext, which is all a unary call produces. */
    private CheckAvailabilityResponse call(RequestedLine... lines) {
        AtomicReference<CheckAvailabilityResponse> captured = new AtomicReference<>();

        stockCheck.checkAvailability(
            CheckAvailabilityRequest.newBuilder().addAllLines(java.util.List.of(lines)).build(),
            new StreamObserver<>() {
                @Override public void onNext(CheckAvailabilityResponse value) {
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
