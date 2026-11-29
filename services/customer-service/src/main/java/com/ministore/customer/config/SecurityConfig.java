package com.ministore.customer.config;

import com.ministore.common.security.BearerChallenge;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.web.SecurityFilterChain;

/**
 * TWO CHAINS SINCE TASK-205, where there was one.
 *
 * customer-service now serves both account domains, as order-service has since
 * TASK-096. The previous single chain verified storefront tokens only, and its
 * own comment in `application.yml` said "nothing in this service answers to a
 * dashboard token" — true until this task, and corrected there.
 *
 * WHY THE STAFF LISTING LIVES HERE AT ALL, since that was the open decision
 * TASK-205's status recorded. customer-service owns the `customers` table, and
 * the first architecture constraint is that each service owns its data and no
 * other service queries it directly. So a staff listing is either an endpoint on
 * this service or a violation. The alternatives considered and rejected:
 *
 *   - **The dashboard calls the existing `/api/v1/customers/me` endpoints.** It
 *     cannot. TASK-080 authorizes by OWNERSHIP, comparing `CurrentUser.id()`
 *     against the row, so an internal token has no path through them BY DESIGN
 *     — and there is no "list" among them at all.
 *   - **A new aggregating endpoint on the gateway.** That puts business logic
 *     and a database reach into a router whose job is routing, and the gateway
 *     has no datasource.
 *   - **Give the dashboard a customer token.** This is the one the two-domain
 *     rule actually forbids: customer accounts must never reach the dashboard,
 *     and minting a storefront token for staff inverts that.
 *
 * THE SPLIT IS BY PATH AND THE ORDER MATTERS. Spring tries each chain's
 * securityMatcher in @Order sequence and the first match wins, so the narrower
 * internal path comes first. Written the other way round, the customer chain
 * would have to EXCLUDE `/api/v1/internal/**` — a negative matcher, which is the
 * kind that quietly stops matching when someone adds a route.
 *
 * @EnableMethodSecurity is what makes @PreAuthorize run, and it is new here:
 * there was nothing to check before, because a customer token carries no
 * permissions and ownership is verified in the service against the subject.
 */
@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    /**
     * The dashboard's staff reads. First, because it is the narrower path.
     *
     * A CUSTOMER TOKEN PRESENTED HERE FAILS AT THE SIGNATURE —
     * `internalJwtDecoder` holds only the internal issuer's public key — so the
     * separation does not depend on the audience check that follows it, nor on
     * the `@PreAuthorize` after that. Three independent refusals, the first of
     * which is cryptographic.
     */
    @Bean
    @Order(1)
    public SecurityFilterChain internalChain(HttpSecurity http,
                                             JwtDecoder internalJwtDecoder,
                                             JwtAuthenticationConverter
                                                 internalJwtAuthenticationConverter)
        throws Exception {
        http
            .securityMatcher("/api/v1/internal/customers/**")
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
     * Unchanged in behaviour from the single chain this replaces. The service
     * sits behind the gateway — the gateway's own securityMatcher covers only
     * the internal and admin prefixes — so this chain is what rejects
     * unauthenticated callers, and 401 is correct for them.
     *
     * The actuator stays open so `start-all.sh` can see the service is up.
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
