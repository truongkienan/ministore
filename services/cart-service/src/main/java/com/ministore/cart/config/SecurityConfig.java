package com.ministore.cart.config;

import com.ministore.common.security.BearerChallenge;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Cart paths are permitAll, and that is not laziness — it is what guest carts
 * require. TASK-086 is "Guest cart and merge on login", and
 * database-design.md keys carts as cart:guest:{guestToken} with a 30-day TTL
 * alongside cart:customer:{customerId} at 90 days. A shopper must be able to
 * fill a cart before any login exists.
 *
 * The decoder is still configured, and that combination is the point: the
 * bearer filter runs regardless of the authorization rules, so a customer token
 * IS parsed when one is supplied and CurrentUser.id() returns the subject,
 * while a guest simply has none. TASK-084 branches on exactly that.
 *
 * A MALFORMED token still fails with 401 rather than being treated as a guest,
 * which is correct — a broken credential is an error, not anonymity.
 *
 * anyRequest().authenticated() keeps the safe default for anything added later
 * that is not a cart path.
 */
@Configuration
public class SecurityConfig {

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http,
                                           JwtDecoder jwtDecoder) throws Exception {
        http
            .csrf(csrf -> csrf.disable())
            .sessionManagement(session ->
                session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(auth -> auth
                .requestMatchers("/api/v1/cart/**", "/actuator/**").permitAll()
                .anyRequest().authenticated())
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
                .jwt(jwt -> jwt.decoder(jwtDecoder)));
        return http.build();
    }
}
