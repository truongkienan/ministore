package com.ministore.common.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.Optional;
import java.util.UUID;

/**
 * Resolves who is acting and from where, for audit records.
 *
 * Every value is Optional on purpose: an event may have no authenticated actor
 * (a failed login) and no request at all (a Kafka consumer or a startup runner).
 */
public final class CurrentUser {

    private static final String FORWARDED_FOR = "X-Forwarded-For";

    private CurrentUser() {
    }

    public static Optional<Jwt> jwt() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication instanceof JwtAuthenticationToken token) {
            return Optional.of(token.getToken());
        }
        if (authentication != null && authentication.getPrincipal() instanceof Jwt jwt) {
            return Optional.of(jwt);
        }
        return Optional.empty();
    }

    public static Optional<UUID> id() {
        return jwt().map(Jwt::getSubject).map(UUID::fromString);
    }

    public static Optional<String> claim(String name) {
        return jwt().map(jwt -> jwt.getClaimAsString(name));
    }

    /**
     * The first entry of X-Forwarded-For when present, since behind the gateway
     * getRemoteAddr() is the gateway itself. A caller reaching a service directly
     * can forge this header — which is why the gateway must be the only ingress.
     */
    public static Optional<String> ipAddress() {
        return request().map(req -> {
            String forwarded = req.getHeader(FORWARDED_FOR);
            if (forwarded != null && !forwarded.isBlank()) {
                return forwarded.split(",")[0].trim();
            }
            return req.getRemoteAddr();
        });
    }

    public static Optional<String> userAgent() {
        return request().map(req -> req.getHeader("User-Agent"));
    }

    private static Optional<HttpServletRequest> request() {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (attributes instanceof ServletRequestAttributes servlet) {
            return Optional.of(servlet.getRequest());
        }
        return Optional.empty();
    }
}
