package com.ministore.common.web;

import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;

import java.io.IOException;

/**
 * Attaches the current correlation ID to every outbound HTTP call.
 *
 * Without this the ID stops at the service boundary: the inbound filter sets it,
 * the service logs with it, and then the next service starts a fresh one — making
 * a single user action untraceable past the first hop.
 */
public class CorrelationIdInterceptor implements ClientHttpRequestInterceptor {

    @Override
    public ClientHttpResponse intercept(HttpRequest request,
                                        byte[] body,
                                        ClientHttpRequestExecution execution) throws IOException {
        String id = CorrelationId.current();
        if (id != null && !request.getHeaders().containsHeader(CorrelationId.HEADER)) {
            request.getHeaders().add(CorrelationId.HEADER, id);
        }
        return execution.execute(request, body);
    }
}
