package com.ministore.payment.config;

import com.ministore.common.security.BearerChallenge;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.web.SecurityFilterChain;

/**
 * DENY BY DEFAULT, with only actuator open — TASK-101, now authenticating
 * customers for TASK-105.
 *
 * ---------------------------------------------------------------------------
 * THE SKELETON'S QUESTION IS ANSWERED: THIS SERVICE SERVES CUSTOMERS.
 * ---------------------------------------------------------------------------
 * TASK-101 left a note here saying a later task would "decide whether a payment
 * is driven by a customer token, an internal token, or only by an order-events
 * consumer, and the answer determines which of the two account domains it
 * validates against". TASK-105 answers it: **the storefront issuer, and only
 * that one.**
 *
 * A shopper pays for their own order. Nothing on the dashboard creates or
 * captures a payment, and adding an internal chain would mean deciding that
 * staff can take money on a customer's behalf — a product question nobody has
 * asked. Cash on Delivery stays what it was: driven entirely by Kafka, through
 * no HTTP surface at all.
 *
 * ---------------------------------------------------------------------------
 * AUTHORIZATION IS BY OWNERSHIP, AND IT IS NOT IN THIS FILE.
 * ---------------------------------------------------------------------------
 * A customer token carries no roles and no permissions, so there is nothing to
 * express here beyond "authenticated". The real rule — a shopper may only pay
 * for their OWN order — is checked in `PayPalController` against
 * `payments.customer_id`. Without it, any signed-in customer could capture a
 * payment against someone else's order id by guessing a UUID.
 *
 * csrf disabled and sessions STATELESS for the same reason as every other
 * service here — this is a token API, not a browser form application, so there
 * is no session to fixate and no cookie for a forged request to ride.
 */
@Configuration
public class SecurityConfig {

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http,
                                           JwtDecoder customerJwtDecoder) throws Exception {
        http
            .csrf(csrf -> csrf.disable())
            .sessionManagement(session ->
                session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(auth -> auth
                .requestMatchers("/actuator/**").permitAll()
                /*
                 * TASK-106. THE ONE UNAUTHENTICATED ENDPOINT, and it is
                 * unauthenticated because PayPal cannot hold a customer token
                 * — not because it is unimportant. `PayPalWebhookVerifier` is
                 * the whole door: it checks the signature with PayPal itself
                 * and FAILS CLOSED on every path that cannot reach a definite
                 * SUCCESS, including an unset PAYPAL_WEBHOOK_ID, which is the
                 * state in development today.
                 *
                 * Matched EXACTLY rather than with a wildcard. `/paypal/**`
                 * would open anything later added under that prefix, and the
                 * next thing added under a payments path should start closed
                 * like everything else here.
                 */
                .requestMatchers("/api/v1/payments/paypal/webhook").permitAll()
                .anyRequest().authenticated())
            /*
             * THE CHALLENGE NAMES NO INTERNAL URL — see BearerChallenge in
             * `common`. Spring Security 7 appends
             * resource_metadata="http://<this service>/..." to every
             * WWW-Authenticate header, and the gateway rewrites Host to the
             * downstream service, so without this the browser learns the
             * internal topology. It must be passed explicitly: oauth2ResourceServer
             * takes no entry point from the context, so a new chain that forgets
             * it leaks again (v11.63).
             */
            .oauth2ResourceServer(oauth2 -> oauth2
                .authenticationEntryPoint(BearerChallenge.withoutResourceMetadata())
                .jwt(jwt -> jwt.decoder(customerJwtDecoder)));
        return http.build();
    }
}
