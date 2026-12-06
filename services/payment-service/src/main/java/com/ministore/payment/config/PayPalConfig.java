package com.ministore.payment.config;

import com.ministore.payment.client.PayPalOrdersClient;
import com.ministore.payment.client.PayPalWebhookVerifier;
import com.ministore.payment.client.PayPalTokenClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

/**
 * Transport for the PayPal clients — TASK-104.
 *
 * ---------------------------------------------------------------------------
 * THE STATIC `RestClient.builder()`, NOT THE INJECTABLE BEAN, AND THAT IS A
 * DEPENDENCY DECISION THIS PROJECT HAS ALREADY MADE TWICE.
 * ---------------------------------------------------------------------------
 * `PayPalTokenClient` was first annotated `@Component`, and CI refused to start
 * the context:
 *
 *     Parameter 0 of constructor in PayPalTokenClient required a bean of type
 *     'org.springframework.web.client.RestClient$Builder' that could not be found.
 *
 * **The injectable `RestClient.Builder` bean needs spring-boot-starter-restclient.**
 * payment-service depends on data-jpa, postgresql, flyway and kafka, and on no
 * web or restclient starter at all — it has been a purely event-driven service
 * since TASK-101.
 *
 * `ServiceTokenClient` in `common` had already hit this and recorded the way
 * out in its own class comment: the STATIC `RestClient.builder()` needs no
 * starter, so a configuration class can call it and hand the result to a plain
 * constructor. order-service is the one place that genuinely injects the bean,
 * and its `RestClientConfig` explains why — it wants Boot's shared customizers
 * applied to an interceptor. **There is no interceptor on the PayPal calls**,
 * so the bean buys nothing here and the starter would be a dependency added for
 * nothing.
 *
 * WHEN TASK-105 ADDS CONTROLLERS this service will gain a web starter, and the
 * injectable builder will become available. That is not a reason to switch:
 * the static builder will still be correct, and switching would reintroduce the
 * coupling for no gain. Revisit only if the PayPal calls ever need a shared
 * customizer — an interceptor, a common timeout, metrics — which is exactly
 * what order-service has.
 */
@Configuration
public class PayPalConfig {

    /**
     * The token client, constructed rather than scanned.
     *
     * A `@Bean` method instead of `@Component` purely so the builder can come
     * from the static factory. The constructor still takes a Builder rather
     * than a built `RestClient` because `PayPalTokenClientTest` supplies one
     * carrying a stub request factory, which is how the cache is measured by
     * counting requests.
     */
    @Bean
    public PayPalTokenClient payPalTokenClient(PayPalProperties paypal) {
        return new PayPalTokenClient(RestClient.builder(), paypal);
    }

    /**
     * The Orders v2 client — TASK-105.
     *
     * Same static builder for the same reason, and a separate `RestClient` from
     * the token client's rather than a shared one: they carry different
     * authentication (basic against bearer) and sharing one would invite a
     * caller to send the wrong credential to the wrong endpoint.
     */
    @Bean
    public PayPalOrdersClient payPalOrdersClient(PayPalTokenClient tokens,
                                                PayPalProperties paypal) {
        return new PayPalOrdersClient(RestClient.builder(), tokens, paypal);
    }

    /**
     * The webhook signature verifier — TASK-106.
     *
     * Static builder again, same reason. Its own `RestClient` rather than the
     * orders one because they talk to different APIs; sharing would only
     * couple them.
     */
    @Bean
    public PayPalWebhookVerifier payPalWebhookVerifier(PayPalTokenClient tokens,
                                                       PayPalProperties paypal) {
        return new PayPalWebhookVerifier(RestClient.builder(), tokens, paypal);
    }
}