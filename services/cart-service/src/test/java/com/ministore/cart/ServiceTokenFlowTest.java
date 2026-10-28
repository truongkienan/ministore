package com.ministore.cart;

import com.ministore.cart.client.ProductLookupClient;
import com.ministore.common.client.ServiceTokenClient;
import com.ministore.common.client.ServiceTokenProperties;
import com.ministore.common.exception.UpstreamUnavailableException;
import com.ministore.catalog.grpc.GetVariantsRequest;
import com.ministore.catalog.grpc.GetVariantsResponse;
import com.ministore.catalog.grpc.ProductLookupGrpc;
import com.sun.net.httpserver.HttpServer;
import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.ClientCall;
import io.grpc.ClientInterceptor;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.Server;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.grpc.client.interceptor.security.BearerTokenAuthenticationInterceptor;
import org.springframework.grpc.client.interceptor.security.TokenSupplier;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The seam the live wire checks could not cover, TASK-197 Stage 3.
 *
 * Those checks proved catalog's side: a real service token is accepted, a missing
 * token is UNAUTHENTICATED, and a token without product:read is PERMISSION_DENIED.
 * What they could not prove is that cart-service's own token travels from
 * ServiceTokenClient through BearerTokenAuthenticationInterceptor onto the call —
 * cart-service has no endpoint that triggers a cart render until TASK-084.
 *
 * No Spring context and no containers. Both collaborators take their dependencies
 * by constructor, so a real HTTP server and a real in-process gRPC server are
 * enough, and the test runs in milliseconds.
 */
class ServiceTokenFlowTest {

    private static final Metadata.Key<String> AUTHORIZATION =
        Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER);

    private HttpServer tokenEndpoint;
    private Server grpcServer;
    private ManagedChannel channel;

    /** What the fake issuer hands out, and how many times it was asked. */
    private final AtomicInteger tokenRequests = new AtomicInteger();
    private final AtomicReference<String> nextToken = new AtomicReference<>("token-one");
    private final AtomicInteger tokenLifetimeSeconds = new AtomicInteger(600);
    private final AtomicInteger tokenHttpStatus = new AtomicInteger(200);

    /** What the fake catalog saw. */
    private final AtomicReference<String> observedAuthorization = new AtomicReference<>();
    private final AtomicReference<Status> grpcFailure = new AtomicReference<>();

    @BeforeEach
    void startFakes() throws Exception {
        tokenEndpoint = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        tokenEndpoint.createContext("/api/v1/auth/internal/service-token", exchange -> {
            tokenRequests.incrementAndGet();
            int status = tokenHttpStatus.get();
            String body = status == 200
                ? "{\"accessToken\":\"" + nextToken.get() + "\","
                + "\"tokenType\":\"Bearer\","
                + "\"expiresIn\":" + tokenLifetimeSeconds.get() + "}"
                : "{\"code\":\"INVALID_CLIENT\",\"message\":\"Client authentication failed.\"}";

            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        tokenEndpoint.start();

        String serverName = InProcessServerBuilder.generateName();
        grpcServer = InProcessServerBuilder.forName(serverName)
            .directExecutor()
            .addService(new FakeProductLookup())
            .intercept(new CapturingInterceptor())
            .build()
            .start();

        channel = InProcessChannelBuilder.forName(serverName).directExecutor().build();
    }

    @AfterEach
    void stopFakes() {
        channel.shutdownNow();
        grpcServer.shutdownNow();
        tokenEndpoint.stop(0);
    }

    /**
     * The assertion this whole test exists for: the token the issuer handed out is
     * the one that arrives at the server, as a Bearer credential.
     */
    @Test
    void theServiceTokenTravelsOntoTheCallAsABearerCredential() {
        lookupClient().getVariants(List.of("variant-1"));

        assertThat(observedAuthorization.get()).isEqualTo("Bearer token-one");
        assertThat(tokenRequests.get()).isEqualTo(1);
    }

    /**
     * A ten-minute token must not be re-fetched per call. Without caching, every
     * cart render would add an issuance round trip to the path that gRPC was
     * chosen to keep fast.
     */
    @Test
    void aFreshTokenIsReusedAcrossCalls() {
        ProductLookupClient client = lookupClient();

        client.getVariants(List.of("variant-1"));
        client.getVariants(List.of("variant-2"));
        client.getVariants(List.of("variant-3"));

        assertThat(tokenRequests.get()).isEqualTo(1);
        assertThat(observedAuthorization.get()).isEqualTo("Bearer token-one");
    }

    /**
     * renewBefore exceeding the lifetime makes every token stale on arrival, which
     * is the renewal path without waiting ten minutes for it.
     */
    @Test
    void aTokenInsideTheRenewalWindowIsFetchedAgain() {
        tokenLifetimeSeconds.set(30);
        ProductLookupClient client = lookupClient(Duration.ofSeconds(60));

        client.getVariants(List.of("variant-1"));
        nextToken.set("token-two");
        client.getVariants(List.of("variant-2"));

        assertThat(tokenRequests.get()).isEqualTo(2);

        // The renewed token is the one used, not the stale cached one.
        assertThat(observedAuthorization.get()).isEqualTo("Bearer token-two");
    }

    @Test
    void refusedCredentialsSurfaceAsServiceUnavailableNotAsFiveHundred() {
        tokenHttpStatus.set(401);

        assertThatThrownBy(() -> lookupClient().getVariants(List.of("variant-1")))
            .isInstanceOf(UpstreamUnavailableException.class);

        // Nothing reached catalog: the call never got a token to present.
        assertThat(observedAuthorization.get()).isNull();
    }

    @Test
    void anUnreachableIssuerSurfacesAsServiceUnavailable() {
        tokenEndpoint.stop(0);

        assertThatThrownBy(() -> lookupClient().getVariants(List.of("variant-1")))
            .isInstanceOf(UpstreamUnavailableException.class);
    }

    /**
     * A gRPC status must not escape as a StatusRuntimeException. It would reach
     * GlobalExceptionHandler's Exception catch-all and be reported as 500 — the
     * trap Stage 1 hit with BadCredentialsException.
     */
    @Test
    void aPermissionDeniedFromCatalogBecomesServiceUnavailable() {
        grpcFailure.set(Status.PERMISSION_DENIED.withDescription("missing product:read"));

        assertThatThrownBy(() -> lookupClient().getVariants(List.of("variant-1")))
            .isInstanceOf(UpstreamUnavailableException.class)
            .hasMessageNotContaining("product:read");
    }

    @Test
    void anEmptyCartDoesNotCallCatalogAtAll() {
        GetVariantsResponse response = lookupClient().getVariants(List.of());

        assertThat(response.getVariantsCount()).isZero();
        assertThat(observedAuthorization.get()).isNull();
        assertThat(tokenRequests.get()).isZero();
    }

    // --- wiring, identical in shape to CatalogGrpcConfig ---

    private ProductLookupClient lookupClient() {
        return lookupClient(Duration.ofSeconds(60));
    }

    private ProductLookupClient lookupClient(Duration renewBefore) {
        ServiceTokenProperties properties = new ServiceTokenProperties(
            "http://127.0.0.1:" + tokenEndpoint.getAddress().getPort(),
            "cart-service",
            "a-test-secret",
            renewBefore);

        // withDefaultTransport rather than the RestClient constructor: it is what
        // GrpcClientConfig calls, so the factory and its 5s read timeout are on
        // the tested path instead of being bypassed by the test's own wiring.
        ServiceTokenClient tokens = ServiceTokenClient.withDefaultTransport(properties);

        // Built the same way CatalogGrpcConfig builds it, including the explicitly
        // typed supplier that disambiguates the interceptor's constructors.
        TokenSupplier supplier = tokens::currentToken;
        ClientInterceptor bearer = new BearerTokenAuthenticationInterceptor(supplier);

        return new ProductLookupClient(
            ProductLookupGrpc.newBlockingStub(channel).withInterceptors(bearer));
    }

    // --- fakes ---

    private final class CapturingInterceptor implements ServerInterceptor {
        @Override
        public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(
            ServerCall<ReqT, RespT> call, Metadata headers, ServerCallHandler<ReqT, RespT> next) {

            observedAuthorization.set(headers.get(AUTHORIZATION));
            return next.startCall(call, headers);
        }
    }

    private final class FakeProductLookup extends ProductLookupGrpc.ProductLookupImplBase {
        @Override
        public void getVariants(GetVariantsRequest request,
                                StreamObserver<GetVariantsResponse> observer) {

            Status failure = grpcFailure.get();
            if (failure != null) {
                observer.onError(new StatusRuntimeException(failure));
                return;
            }
            observer.onNext(GetVariantsResponse.newBuilder()
                .addAllMissingVariantIds(request.getVariantIdsList())
                .build());
            observer.onCompleted();
        }
    }
}
