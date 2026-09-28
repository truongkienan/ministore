package com.ministore.gateway.web;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;

/**
 * Makes any inbound X-User-* header invisible to everything downstream.
 *
 * No service reads these today, so this changes no behaviour — it closes a trap.
 * The moment a service trusts X-User-Id or X-User-Perms instead of the token, a
 * client could send it and become anyone. authentication.md has promised this
 * strip since TASK-007; nothing implemented it until now.
 *
 * Identity comes from the JWT signature, never from a header a client can write.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class IdentityHeaderStrippingFilter implements Filter {

    private static final String PREFIX = "x-user-";

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
        throws IOException, ServletException {

        if (request instanceof HttpServletRequest http) {
            chain.doFilter(new StrippedRequest(http), response);
        } else {
            chain.doFilter(request, response);
        }
    }

    private static boolean isStripped(String name) {
        return name != null && name.toLowerCase(Locale.ROOT).startsWith(PREFIX);
    }

    private static final class StrippedRequest extends HttpServletRequestWrapper {

        StrippedRequest(HttpServletRequest request) {
            super(request);
        }

        @Override
        public String getHeader(String name) {
            return isStripped(name) ? null : super.getHeader(name);
        }

        @Override
        public Enumeration<String> getHeaders(String name) {
            return isStripped(name) ? Collections.emptyEnumeration() : super.getHeaders(name);
        }

        @Override
        public Enumeration<String> getHeaderNames() {
            List<String> kept = Collections.list(super.getHeaderNames()).stream()
                .filter(name -> !isStripped(name))
                .toList();
            return Collections.enumeration(kept);
        }
    }
}
