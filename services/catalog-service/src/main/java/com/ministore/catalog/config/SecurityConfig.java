package com.ministore.catalog.config;

import com.ministore.common.security.BearerChallenge;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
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
 */
@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http,
                                           JwtAuthenticationConverter converter) throws Exception {
        http
            .csrf(csrf -> csrf.disable())
            .sessionManagement(session ->
                session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(auth -> auth
                .requestMatchers("/actuator/**", "/media/**", "/api/v1/shop/**").permitAll()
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
                .jwt(jwt -> jwt.jwtAuthenticationConverter(converter)));
        return http.build();
    }
}
