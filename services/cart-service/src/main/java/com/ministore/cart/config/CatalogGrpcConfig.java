package com.ministore.cart.config;

import com.ministore.cart.client.ServiceTokenClient;
import com.ministore.catalog.grpc.ProductLookupGrpc;
import io.grpc.ManagedChannel;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.grpc.client.GrpcChannelFactory;
import org.springframework.grpc.client.interceptor.security.BearerTokenAuthenticationInterceptor;
import org.springframework.grpc.client.interceptor.security.TokenSupplier;

/**
 * The project's first gRPC client. catalog-service and inventory-service are
 * servers; nothing was a caller until now.
 *
 * The stub package is com.ministore.catalog.grpc even though this is cart-service,
 * because the proto is a copy of catalog's and the package names the contract's
 * owner rather than the generating module. Keeping it identical is what makes the
 * two copies comparable — see the Change Log on why the proto is duplicated
 * rather than shared, and the task that will extract it.
 */
@Configuration
public class CatalogGrpcConfig {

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
}
