package com.ministore.address.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

/**
 * The hierarchy lookups are public. They are published government reference data
 * with nothing sensitive in them, and a guest shopper needs them at checkout
 * before any login exists — cart-service supports guest carts explicitly, so
 * requiring a token here would break checkout for anyone not signed in.
 *
 * This service issues no tokens and owns no customer data, so it has no
 * JwtDecoder and nothing to authenticate against.
 */
@Configuration
public class SecurityConfig {

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
            .csrf(csrf -> csrf.disable())
            .sessionManagement(session ->
                session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(auth -> auth
                .requestMatchers("/api/v1/addresses/**", "/actuator/**").permitAll()
                .anyRequest().authenticated());
        return http.build();
    }
}
