package com.ministore.payment.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

/**
 * DENY BY DEFAULT, with only actuator open — TASK-101.
 *
 * Nothing else exists yet, so anyEntry().authenticated() is the whole policy and
 * every future endpoint starts closed. That ordering is deliberate: a payment
 * endpoint that is public by accident is worse than one that is unreachable, and
 * a skeleton whose default is permitAll would hand that mistake to TASK-103.
 *
 * NO JwtDecoder and no issuer configuration yet. This service authenticates
 * nobody today; TASK-103 will decide whether a payment is driven by a customer
 * token, an internal token, or only by an order-events consumer, and the answer
 * determines which of the two account domains it validates against. Guessing now
 * would mean wiring a decoder against an issuer nothing has chosen.
 *
 * Note what "authenticated" means with no decoder present: every non-actuator
 * request is refused, because there is no mechanism that could satisfy it. That
 * is the intended state for a skeleton whose expected result is only "starts and
 * reports healthy".
 *
 * csrf disabled and sessions STATELESS for the same reason as every other
 * service here — this is a token API, not a browser form application, so there
 * is no session to fixate and no cookie for a forged request to ride.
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
                .requestMatchers("/actuator/**").permitAll()
                .anyRequest().authenticated());
        return http.build();
    }
}
