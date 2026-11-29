package com.ministore.gateway.config;

import com.ministore.common.security.BearerChallenge;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.List;

/**
 * Two chains, evaluated in order.
 *
 * The internal API is verified here and again in internal-identity-service.
 * The duplication is deliberate: a call arriving directly on 8092, bypassing the
 * gateway, must still fail. Network position is not authentication.
 */
@Configuration
public class SecurityConfig {

    @Bean
    @Order(1)
    public SecurityFilterChain internalApiChain(HttpSecurity http,
                                                JwtDecoder internalJwtDecoder) throws Exception {
        http
            .securityMatcher("/api/v1/internal/**", "/api/v1/admin/**")
            .csrf(csrf -> csrf.disable())
            .cors(cors -> cors.configurationSource(corsConfigurationSource()))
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
                .jwt(jwt -> jwt.decoder(internalJwtDecoder)));
        return http.build();
    }

    /**
     * The auth endpoints of both domains, plus actuator. These cannot require a
     * token — they are how a token is obtained. Each is still guarded downstream:
     * login by credentials, password change by its typ=password_change token.
     */
    @Bean
    @Order(2)
    public SecurityFilterChain openChain(HttpSecurity http) throws Exception {
        http
            .csrf(csrf -> csrf.disable())
            .cors(cors -> cors.configurationSource(corsConfigurationSource()))
            .authorizeHttpRequests(auth -> auth.anyRequest().permitAll());
        return http.build();
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOrigins(List.of(
            "http://localhost:4200",
            "http://localhost:4201"));
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("*"));
        /*
         * X-Cart-Token is LOAD-BEARING, not diagnostic — added by TASK-125.
         *
         * cart-service mints a guest-cart token and returns it in this header
         * on the one request that creates it. A response header the browser
         * does not expose is INVISIBLE TO JAVASCRIPT even though it arrives
         * intact, so without this entry every guest "add to cart" mints a cart
         * the client can never refer to again: the basket never accumulates
         * past one line, and nothing errors or logs. It works under curl and
         * fails only in a browser, which is the worst place for a difference.
         */
        config.setExposedHeaders(List.of("X-Correlation-Id", "X-Cart-Token"));
        config.setAllowCredentials(true);
        config.setMaxAge(3600L);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return source;
    }
}
