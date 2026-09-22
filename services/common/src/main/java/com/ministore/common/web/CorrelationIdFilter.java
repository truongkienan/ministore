package com.ministore.common.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;

/**
 * Gives every request a correlation ID, reusing the caller's if one was sent.
 *
 * One customer action crosses several services; a shared ID is what lets you
 * follow it through all of their logs.
 */
public class CorrelationIdFilter extends OncePerRequestFilter implements Ordered {

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String incoming = request.getHeader(CorrelationId.HEADER);
        String id = (incoming == null || incoming.isBlank())
                ? UUID.randomUUID().toString()
                : incoming;

        CorrelationId.set(id);
        response.setHeader(CorrelationId.HEADER, id);

        try {
            chain.doFilter(request, response);
        } finally {
            CorrelationId.clear();
        }
    }
}