package com.ministore.common.error;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.List;

/**
 * The single error shape returned by every service. Clients parse one format,
 * never a different one per service.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ErrorResponse(
        Instant timestamp,
        int status,
        String code,
        String message,
        String path,
        String correlationId,
        List<FieldError> fieldErrors
) {

    public record FieldError(String field, String message) {
    }

    public static ErrorResponse of(int status, String code, String message,
                                   String path, String correlationId) {
        return new ErrorResponse(Instant.now(), status, code, message, path, correlationId, null);
    }

    public static ErrorResponse withFieldErrors(int status, String code, String message,
                                                String path, String correlationId,
                                                List<FieldError> fieldErrors) {
        return new ErrorResponse(Instant.now(), status, code, message, path, correlationId, fieldErrors);
    }
}