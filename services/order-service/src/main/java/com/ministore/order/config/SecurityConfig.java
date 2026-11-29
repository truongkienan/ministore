package com.ministore.order.config;

import com.ministore.common.security.BearerChallenge;
import org.springframework.context.annotation.Bean;
import org.springframework.core.annotation.Order;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Two chains, because order-service serves two account domains — the project's
 * first. Change Log v8.9 records why one cannot do: the issuers sign with
 * different key pairs, so each chain needs its own decoder.
 *
 * The split is by path, and the ORDER matters. Spring tries each chain's
 * securityMatcher in @Order sequence and the first match wins, so the narrower
 * internal path must come first — /api/v1/orders/** would otherwise have to be
 * written to exclude /api/v1/internal/orders/**, which is the kind of negative
 * matcher that quietly stops matching when someone adds a route.
 *
 * @EnableMethodSecurity is what makes @PreAuthorize run, and it is here for the
 * INTERNAL side only in effect: TASK-096's endpoints are guarded by order:read
 * and order:update. The customer side has nothing to check — a customer token
 * carries no roles and no permissions, and TASK-094 authorizes by ownership
 * against the token subject, exactly as TASK-080 and TASK-084 do.
 */
@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    /**
     * The dashboard and the saga. First, because it is the narrower path.
     *
     * A customer token presented here fails at the SIGNATURE — internalJwtDecoder
     * holds only the internal issuer's public key — so the separation does not
     * depend on the audience check that follows it.
     */
    @Bean
    @Order(1)
    public SecurityFilterChain internalChain(HttpSecurity http,
                                             JwtDecoder internalJwtDecoder,
                                             JwtAuthenticationConverter
                                                 internalJwtAuthenticationConverter)
        throws Exception {
        http
            .securityMatcher("/api/v1/internal/orders/**")
            .csrf(csrf -> csrf.disable())
            .sessionManagement(session ->
                session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(auth -> auth.anyRequest().authenticated())
            /*
             * THE CHALLENGE NAMES NO INTERNAL URL — see BearerChallenge.
             * Spring Security 7 puts a `resource_metadata` parameter carrying
             * THIS service's host and port into every WWW-Authenticate header,
             * and the gateway rewrites Host to the downstream service — so a
             * browser learned the internal topology from any 401. Per chain,
             * because oauth2ResourceServer takes no entry point from the context.
             */
            .oauth2ResourceServer(oauth2 -> oauth2
                .authenticationEntryPoint(BearerChallenge.withoutResourceMetadata())
                .jwt(jwt -> jwt
                .decoder(internalJwtDecoder)
                .jwtAuthenticationConverter(internalJwtAuthenticationConverter)));
        return http.build();
    }

    /**
     * Customers, and the default for everything else.
     *
     * No converter: a customer token grants no authorities, so one would map
     * nothing. Ownership is checked in the service against the token subject.
     *
     * Unlike cart-service there is no permitAll here — a guest cannot have an
     * order history, and checkout requires a customer. The actuator is open so
     * start-all.sh can see the service is up.
     */
    @Bean
    @Order(2)
    public SecurityFilterChain customerChain(HttpSecurity http,
                                             JwtDecoder customerJwtDecoder) throws Exception {
        http
            .csrf(csrf -> csrf.disable())
            .sessionManagement(session ->
                session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(auth -> auth
                .requestMatchers("/actuator/**").permitAll()
                .anyRequest().authenticated())
            .oauth2ResourceServer(oauth2 -> oauth2
                .authenticationEntryPoint(BearerChallenge.withoutResourceMetadata())
                .jwt(jwt -> jwt.decoder(customerJwtDecoder)));
        return http.build();
    }
}
