package com.ministore.notification.config;

import com.ministore.common.security.BearerChallenge;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.web.SecurityFilterChain;

/**
 * DENY BY DEFAULT, with only actuator open — TASK-110, now authenticating
 * customers for TASK-115.
 *
 * ---------------------------------------------------------------------------
 * THE SKELETON'S QUESTION IS ANSWERED: THIS SERVICE SERVES CUSTOMERS.
 * ---------------------------------------------------------------------------
 * TASK-110 left this chain with no `JwtDecoder` at all, which v11.42 records
 * the consequence of: a chain with no authentication mechanism answers **403**
 * from `Http403ForbiddenEntryPoint` rather than 401, because a 401 is a
 * CHALLENGE and only a mechanism can issue one. Wiring the resource server
 * flips that, which is why `NotificationApiTest` asserts 401 — it is the
 * signal that the mechanism actually arrived.
 *
 * **The storefront issuer, and only that one.** A shopper reads their own
 * notifications; nothing on the dashboard reads them. An internal chain would
 * mean deciding that staff can read a customer's messages, which no task has
 * asked for.
 *
 * ---------------------------------------------------------------------------
 * THERE IS NO OWNERSHIP CHECK, BECAUSE THERE IS NO ID TO CHECK.
 * ---------------------------------------------------------------------------
 * Every endpoint is `/api/v1/me/notifications/...` and takes the customer id
 * from the token subject. payment-service needed an explicit check because its
 * paths carry an `{orderId}` a caller could substitute; here there is nothing
 * to substitute, which is the stronger arrangement and the reason for the
 * `/me/` prefix.
 *
 * The one exception is marking a single notification read, which does take an
 * id — and `NotificationService` scopes that update by customer id so a
 * foreign id simply matches nothing.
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
