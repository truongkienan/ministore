package com.ministore.order.config;

import com.ministore.catalog.grpc.ProductLookupGrpc;
import com.ministore.common.client.ServiceTokenClient;
import com.ministore.common.client.ServiceTokenProperties;
import com.ministore.inventory.grpc.StockCheckGrpc;
import io.grpc.ManagedChannel;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.grpc.client.GrpcChannelFactory;
import org.springframework.grpc.client.interceptor.security.BearerTokenAuthenticationInterceptor;
import org.springframework.grpc.client.interceptor.security.TokenSupplier;

/**
 * order-service's gRPC clients, TASK-091: catalog for authoritative price and
 * product detail, inventory for stock. Two separate servers, two channels.
 *
 * The stub packages are com.ministore.catalog.grpc and com.ministore.inventory.grpc
 * even though this is order-service, because the package names the contract's
 * OWNER rather than the module generating it. Both come from `contracts`
 * (TASK-199), so there is one definition of each and an import here visibly
 * reads someone else's.
 *
 * These two use a SERVICE token, while CartClient and CustomerAddressClient
 * propagate the customer's own. Not an inconsistency: catalog's and inventory's
 * decoders trust only the internal key pair, so a customer token fails at the
 * SIGNATURE before any claim is read. The separation between the two account
 * domains is cryptographic, which is authentication.md's central decision —
 * propagation is not an option here regardless of what Q-003 would prefer.
 *
 * ServiceTokenClient and its properties live in common after TASK-200, so both
 * are declared rather than component-scanned, and @EnableConfigurationProperties
 * is required because @ConfigurationPropertiesScan does not reach outside this
 * application's own package.
 */
@Configuration
@EnableConfigurationProperties(ServiceTokenProperties.class)
public class GrpcClientConfig {

    /** One line, because common owns the read timeout. */
    @Bean
    public ServiceTokenClient serviceTokenClient(ServiceTokenProperties properties) {
        return ServiceTokenClient.withDefaultTransport(properties);
    }

    /**
     * BearerTokenAuthenticationInterceptor takes a supplier, which is the whole
     * reason renewal needs no scheduler: it is consulted on every call, so
     * ServiceTokenClient decides then whether the cached token is still fresh. A
     * token captured once at startup would work for ten minutes and then fail
     * forever.
     */
    @Bean
    public ProductLookupGrpc.ProductLookupBlockingStub productLookupStub(
        GrpcChannelFactory channels, ServiceTokenClient serviceTokens) {

        ManagedChannel channel = channels.createChannel("catalog");

        // Declared explicitly rather than inlined. TokenSupplier.token() and
        // Supplier.get() have the same shape — no arguments, returning String —
        // so a bare method reference matches both constructors and the call is
        // ambiguous. TokenSupplier is the framework's purpose-built type.
        TokenSupplier tokenSupplier = serviceTokens::currentToken;

        return ProductLookupGrpc.newBlockingStub(channel)
            .withInterceptors(new BearerTokenAuthenticationInterceptor(tokenSupplier));
    }

    /**
     * A second channel, not a second stub on the first. catalog and inventory
     * are separate servers on separate ports, so "inventory" resolves to its own
     * target in application.yml.
     *
     * The same supplier serves both: one token carries both scopes, so a single
     * ServiceTokenClient covers every upstream. That is the registry's scope
     * list doing its job — one credential, per-server authorization.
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
