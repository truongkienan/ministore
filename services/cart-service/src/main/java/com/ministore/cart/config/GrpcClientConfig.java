package com.ministore.cart.config;

import com.ministore.cart.client.ServiceTokenClient;
import com.ministore.catalog.grpc.ProductLookupGrpc;
import io.grpc.ManagedChannel;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.grpc.client.GrpcChannelFactory;
import org.springframework.grpc.client.interceptor.security.BearerTokenAuthenticationInterceptor;
import org.springframework.grpc.client.interceptor.security.TokenSupplier;
import com.ministore.inventory.grpc.StockCheckGrpc;

/**
 * cart-service's gRPC clients: catalog for product detail and price, inventory
 * for stock availability. Two separate servers on two channels.
 *
 * The stub packages are com.ministore.catalog.grpc and
 * com.ministore.inventory.grpc even though this is cart-service, because the
 * package names the contract's OWNER rather than the module that generates it.
 * Both come from the services/contracts module — TASK-199 — so there is one
 * definition of each contract and an import here visibly reads someone else's.
 *
 * Both stubs share one ServiceTokenClient: a single token carries every scope
 * cart-service holds, with authorization decided per server. That is the
 * registry's scope list doing its job rather than a credential per upstream.
 */
@Configuration
public class GrpcClientConfig {

    /**
     * BearerTokenAuthenticationInterceptor takes a Supplier, which is the whole
     * reason renewal needs no scheduler: the supplier is consulted on every call,
     * so ServiceTokenClient decides then whether the cached token is still fresh.
     * A token captured once at startup would work for ten minutes and then fail
     * forever.
     */
    @Bean
    public ProductLookupGrpc.ProductLookupBlockingStub productLookupStub(
        GrpcChannelFactory channels, ServiceTokenClient serviceTokens) {

        ManagedChannel channel = channels.createChannel("catalog");

        // Declared explicitly, not inlined as a method reference. TokenSupplier's
        // token() and Supplier's get() have the same shape — no arguments,
        // returning String — so a bare method reference matches both constructors
        // and the call is ambiguous. TokenSupplier is the framework's purpose-built
        // type, so it is the one to name.
        TokenSupplier tokenSupplier = serviceTokens::currentToken;

        return ProductLookupGrpc.newBlockingStub(channel)
            .withInterceptors(new BearerTokenAuthenticationInterceptor(tokenSupplier));
    }

    /**
     * A second channel, not a second stub on the same one. catalog and inventory
     * are separate servers on separate ports, so "inventory" resolves to its own
     * target in application.yml.
     *
     * The same TokenSupplier serves both: one token carries both scopes, so a
     * single ServiceTokenClient covers every upstream. That is the registry's
     * scope list doing its job — one credential, per-server authorization.
     */
    @Bean
    public StockCheckGrpc.StockCheckBlockingStub stockCheckStub(
        GrpcChannelFactory channels, ServiceTokenClient serviceTokens) {

        ManagedChannel channel = channels.createChannel("inventory");

        TokenSupplier tokenSupplier = serviceTokens::currentToken;
        return StockCheckGrpc.newBlockingStub(channel)
            .withInterceptors(new BearerTokenAuthenticationInterceptor(tokenSupplier));
    }
}
