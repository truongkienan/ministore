package com.ministore.inventory.service;

import com.ministore.inventory.grpc.CheckAvailabilityRequest;
import com.ministore.inventory.grpc.CheckAvailabilityResponse;
import com.ministore.inventory.grpc.LineAvailability;
import com.ministore.inventory.grpc.RequestedLine;
import com.ministore.inventory.grpc.StockCheckGrpc;
import io.grpc.stub.StreamObserver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.grpc.server.service.GrpcService;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Delegates to StockService.availableByVariant — the same method the REST view
 * uses. That is what makes TASK-073's "both interfaces return consistent
 * availability" true by construction rather than by two implementations
 * happening to agree.
 */
@GrpcService
public class StockCheckGrpcService extends StockCheckGrpc.StockCheckImplBase {

    private static final Logger log = LoggerFactory.getLogger(StockCheckGrpcService.class);

    private final StockService stockService;

    public StockCheckGrpcService(StockService stockService) {
        this.stockService = stockService;
    }

    @Override
    public void checkAvailability(CheckAvailabilityRequest request,
                                  StreamObserver<CheckAvailabilityResponse> responseObserver) {

        Set<UUID> ids = new LinkedHashSet<>();
        for (RequestedLine line : request.getLinesList()) {
            try {
                ids.add(UUID.fromString(line.getVariantId()));
            } catch (IllegalArgumentException ex) {
                // Left out of the lookup; it resolves to available 0 below, so a
                // malformed id fails its own line rather than the whole check.
            }
        }

        Map<UUID, Integer> available = stockService.availableByVariant(ids);

        CheckAvailabilityResponse.Builder response = CheckAvailabilityResponse.newBuilder();
        boolean all = true;

        for (RequestedLine line : request.getLinesList()) {
            int have = 0;
            try {
                have = available.getOrDefault(UUID.fromString(line.getVariantId()), 0);
            } catch (IllegalArgumentException ex) {
                // unparseable id: have stays 0
            }

            // A variant with no stock row is not an error — it is zero available.
            // Inventory may simply not have seen its ProductCreated event yet.
            boolean sufficient = have >= line.getQuantity();
            all &= sufficient;

            response.addLines(LineAvailability.newBuilder()
                .setVariantId(line.getVariantId())
                .setRequested(line.getQuantity())
                .setAvailable(have)
                .setSufficient(sufficient)
                .build());
        }

        log.debug("gRPC CheckAvailability: {} line(s), allAvailable={}",
            request.getLinesCount(), all);

        responseObserver.onNext(response.setAllAvailable(all).build());
        responseObserver.onCompleted();
    }
}
