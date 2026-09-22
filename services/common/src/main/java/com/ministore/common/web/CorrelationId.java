package com.ministore.common.web;

import org.slf4j.MDC;

/**
 * Holds the correlation ID for the current request.
 *
 * Backed by SLF4J's MDC, so every log line written while handling a request
 * carries the ID automatically once the log pattern includes it.
 */
public final class CorrelationId {

    public static final String HEADER = "X-Correlation-Id";
    public static final String MDC_KEY = "correlationId";

    private CorrelationId() {
    }

    public static String current() {
        return MDC.get(MDC_KEY);
    }

    static void set(String value) {
        MDC.put(MDC_KEY, value);
    }

    static void clear() {
        MDC.remove(MDC_KEY);
    }
}