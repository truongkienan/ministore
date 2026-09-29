package com.ministore.address.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Minimal for TASK-052 — there are no endpoints yet beyond actuator.
 *
 * TASK-054 decides the policy for the hierarchy lookups. They are public
 * reference data reached by the storefront's cascading dropdowns, so they are
 * unlikely to need a token; that is a decision for the task that adds them.
 */
@Configuration
public class SecurityConfig {

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
            .csrf(csrf -> csrf.disable())
            .authorizeHttpRequests(auth -> auth
                .requestMatchers("/actuator/**").permitAll()
                .anyRequest().authenticated());
        return http.build();
    }
}
