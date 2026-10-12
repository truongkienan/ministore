package com.ministore.customer.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Everything but actuator requires a customer token, verified here and not at
 * the gateway — the gateway's securityMatcher covers only the internal and
 * admin prefixes, so for storefront routes this service is the only check.
 *
 * The decoder is present from the skeleton onwards deliberately. TASK-071
 * shipped inventory's skeleton without one, and v6.1 recorded the consequence:
 * with no authentication mechanism configured, the entry point answered 403 to
 * unauthenticated callers where 401 is correct.
 *
 * No @EnableMethodSecurity. There are no permissions to check — ownership is
 * compared against the token subject in the service layer, so @PreAuthorize has
 * nothing to say here.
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
                .requestMatchers("/actuator/**").permitAll()
                .anyRequest().authenticated())
            .oauth2ResourceServer(oauth2 -> oauth2.jwt(jwt -> jwt.decoder(jwtDecoder)));
        return http.build();
    }
}
