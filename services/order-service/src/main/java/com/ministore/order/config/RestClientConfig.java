package com.ministore.order.config;

import com.ministore.order.client.CartClient;
import com.ministore.order.client.CustomerClient;
import com.ministore.order.client.CustomerTokenPropagationInterceptor;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * order-service's two REST upstreams, TASK-091: cart-service for the cart,
 * customer-service for the caller's addresses.
 *
 * Both carry the CUSTOMER's propagated token, which is the first implementation
 * of Q-003's resolved policy in this project — see
 * CustomerTokenPropagationInterceptor for why propagation rather than a service
 * token, and why that choice removes the need for any new endpoint in either
 * service.
 *
 * Two separate RestClients rather than one with a relative URI per call: each
 * carries its own baseUrl, so a caller cannot accidentally send a cart request
 * to customer-service. The interceptor and request factory are shared.
 *
 * The injected RestClient.Builder is why order-service needs
 * spring-boot-starter-restclient. common does not: ServiceTokenClient takes a
 * built RestClient and uses the STATIC RestClient.builder(), which needs no
 * starter. The difference is the interceptor — Boot's builder bean is what
 * applies the shared customizers, and that is worth having here.
 */
@Configuration
@EnableConfigurationProperties(UpstreamProperties.class)
public class RestClientConfig {

    @Bean
    public CustomerTokenPropagationInterceptor customerTokenPropagationInterceptor() {
        return new CustomerTokenPropagationInterceptor();
    }

    @Bean
    public CartClient cartClient(RestClient.Builder builder,
                                 UpstreamProperties properties,
                                 CustomerTokenPropagationInterceptor propagation) {

        return new CartClient(
            upstreamClient(builder, properties.cartBaseUrl(), properties, propagation));
    }

    @Bean
    public CustomerClient customerClient(RestClient.Builder builder,
                                         UpstreamProperties properties,
                                         CustomerTokenPropagationInterceptor propagation) {

        return new CustomerClient(
            upstreamClient(builder, properties.customerBaseUrl(), properties, propagation));
    }

    /**
     * A read timeout and nothing else fancy. JdkClientHttpRequestFactory because
     * it is the JDK's own HttpClient with no extra dependency — the same choice
     * ServiceTokenClient makes in common.
     *
     * builder.clone() matters: RestClient.Builder is mutable, and Boot injects
     * ONE prototype-scoped instance per injection point. Configuring it in place
     * twice would leave the second baseUrl on a builder the first client already
     * used, so both would point at whichever was configured last.
     */
    private static RestClient upstreamClient(RestClient.Builder builder,
                                             String baseUrl,
                                             UpstreamProperties properties,
                                             CustomerTokenPropagationInterceptor propagation) {

        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory();
        requestFactory.setReadTimeout(properties.timeout());

        return builder.clone()
            .baseUrl(baseUrl)
            .requestFactory(requestFactory)
            .requestInterceptor(propagation)
            .build();
    }
}
