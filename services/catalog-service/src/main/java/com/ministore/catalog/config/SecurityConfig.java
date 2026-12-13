package com.ministore.catalog.config;

import com.ministore.common.security.BearerChallenge;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Dashboard endpoints require an internal token. TASK-065 adds the public
 * storefront paths and permits them here alongside its own gateway route.
 *
 * The token is verified here as well as at the gateway. A call arriving directly
 * on 8094 must still fail — network position is not authentication.
 *
 * @EnableMethodSecurity is what makes @PreAuthorize run. Without it the
 * annotations compile, the endpoints answer, and every permission check is
 * silently skipped.
 *
 * ---------------------------------------------------------------------------
 * TWO CHAINS SINCE TASK-169, AND ONE CHAIN WAS A LIVE DEFECT.
 * ---------------------------------------------------------------------------
 * This was a SINGLE chain that listed the storefront paths as permitAll and then
 * attached oauth2ResourceServer to the whole thing. **permitAll governs
 * AUTHORIZATION, not AUTHENTICATION.** A bearer token present on a permitAll
 * path is still authenticated first, and a failure there is a 401 before
 * authorization is ever consulted — so the storefront answered 200 to an
 * anonymous request and 401 to the same request carrying a perfectly valid
 * CUSTOMER token, because this service trusts only the INTERNAL issuer.
 *
 * That broke the shop for every signed-in shopper, because the client's
 * authInterceptor attaches the access token to every `/api/` request. Measured
 * against the containerised stack: `GET /api/v1/shop/products?q=Kale` returned
 * 200 with no token and 401 with a customer token, while `/api/v1/customers/me`
 * accepted the same token.
 *
 * NOTHING CAUGHT IT, and the reasons are worth keeping. The Angular specs use
 * HttpTestingController and never reach a real service. CatalogTokenTest proves
 * that BAD tokens are refused, which is a different question from whether a
 * VALID foreign token is ignored on a public path. And no page had ever been
 * loaded against a running catalog-service with a session (v11.58).
 *
 * So the public paths now have their own chain with NO resource server at all:
 * they do not care who the caller is, so they must not try to find out. The
 * alternative — teaching this service to verify customer tokens — would make it
 * trust an issuer it has no use for, purely so it could ignore the result.
 *
 * Accepted cost: a storefront endpoint cannot see the caller's identity. None
 * needs to today. Reversal trigger: a shop endpoint that must vary by customer,
 * such as personalised pricing — at which point that path moves to a chain that
 * verifies the STOREFRONT issuer, not this one.
 */
@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    /**
     * The public surface: storefront reads, product media, actuator.
     *
     * ORDER MATTERS AND IS EXPLICIT. Spring Security takes the first chain whose
     * securityMatcher matches, so this must be declared before the catch-all
     * below; a lower @Order value wins. Without the matcher this chain would
     * swallow the admin paths and every permission check with them.
     *
     * No oauth2ResourceServer, which is the whole point: an Authorization header
     * on these paths is not read, not verified, and not rejected.
     */
    @Bean
    @Order(1)
    public SecurityFilterChain publicChain(HttpSecurity http) throws Exception {
        http
            .securityMatcher("/actuator/**", "/media/**", "/api/v1/shop/**")
            .csrf(csrf -> csrf.disable())
            .sessionManagement(session ->
                session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(auth -> auth.anyRequest().permitAll());
        return http.build();
    }

    /**
     * Everything else — the admin API — against the internal issuer.
     */
    @Bean
    @Order(2)
    public SecurityFilterChain internalChain(HttpSecurity http,
                                             JwtAuthenticationConverter converter) throws Exception {
        http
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
                .jwt(jwt -> jwt.jwtAuthenticationConverter(converter)));
        return http.build();
    }
}
