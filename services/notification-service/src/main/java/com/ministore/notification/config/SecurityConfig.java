package com.ministore.notification.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

/**
 * DENY BY DEFAULT, with only actuator open — TASK-110.
 *
 * Nothing else exists yet, so {@code anyRequest().authenticated()} is the whole
 * policy and every endpoint TASK-115 adds starts closed. That ordering is
 * deliberate and payment-service's skeleton made the same call: an endpoint
 * that is public by accident is worse than one that is unreachable, and a
 * skeleton whose default is permitAll hands that mistake to the next task.
 *
 * It matters more here than it looks. TASK-115's notifications are
 * CUSTOMER-SCOPED and read "newest first per recipient", so an endpoint left
 * open would expose one customer's notification history — titles, bodies and
 * payloads — to anyone who could guess a URL. There is no public read on this
 * service, now or later.
 *
 * NO JwtDecoder AND NO ISSUER CONFIGURATION YET, which is the same choice
 * payment-service's skeleton recorded. This service authenticates nobody today;
 * TASK-115 decides which of the two account domains it validates against, and
 * for a customer-facing read API that will be the CUSTOMER issuer — not the
 * internal one. Wiring a decoder now would mean choosing against an issuer
 * nothing has committed to, and `authentication.md` keeps the two domains
 * strictly separate.
 *
 * Note what "authenticated" means with no decoder present: every non-actuator
 * request is refused, because no mechanism exists that could satisfy it. For a
 * skeleton whose expected result is "starts and reports healthy", that is the
 * intended state rather than a gap.
 *
 * csrf disabled and sessions STATELESS for the same reason as every other
 * service here — a token API has no session to fixate and no cookie for a
 * forged request to ride.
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
