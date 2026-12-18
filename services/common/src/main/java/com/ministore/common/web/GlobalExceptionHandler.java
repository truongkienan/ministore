package com.ministore.common.web;

import com.ministore.common.error.ErrorResponse;
import com.ministore.common.exception.BusinessException;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.List;

/**
 * Turns exceptions into the one error shape every service returns.
 *
 * Extends ResponseEntityExceptionHandler so Spring MVC's own exceptions — wrong
 * method, unsupported media type, unreadable body, path-variable type mismatch —
 * keep their correct status codes. Without that inheritance the catch-all below
 * claims them all and reports a client's mistake as a 500.
 *
 * Expected failures are logged at WARN with no stack trace; unexpected ones at
 * ERROR with the full trace, and their message never reaches the client.
 */
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ErrorResponse> handleBusiness(BusinessException ex,
                                                        HttpServletRequest request) {
        log.warn("{} at {}: {}", ex.code(), request.getRequestURI(), ex.getMessage());

        ErrorResponse body = ErrorResponse.of(
            ex.status().value(),
            ex.code(),
            ex.getMessage(),
            request.getRequestURI(),
            CorrelationId.current());

        return ResponseEntity.status(ex.status()).body(body);
    }

    /**
     * A @PreAuthorize check refused the call. It is thrown inside the
     * DispatcherServlet, so it reaches this advice before Spring Security's
     * ExceptionTranslationFilter could convert it — without this handler a missing
     * permission is reported as a server error.
     */
    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ErrorResponse> handleAccessDenied(AccessDeniedException ex,
                                                            HttpServletRequest request) {
        log.warn("Access denied at {}: {}", request.getRequestURI(), ex.getMessage());

        ErrorResponse body = ErrorResponse.of(
            HttpStatus.FORBIDDEN.value(),
            "ACCESS_DENIED",
            "You do not have permission to perform this action.",
            request.getRequestURI(),
            CorrelationId.current());

        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(body);
    }

    /**
     * A unique or foreign-key constraint refused the write — usually a duplicate a
     * pre-check missed, or two concurrent requests racing the same check. The
     * driver's message names tables, columns and values, so it is logged only.
     */
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ErrorResponse> handleDataIntegrity(DataIntegrityViolationException ex,
                                                             HttpServletRequest request) {
        log.warn("Constraint violation at {}: {}",
            request.getRequestURI(), ex.getMostSpecificCause().getMessage());

        ErrorResponse body = ErrorResponse.of(
            HttpStatus.CONFLICT.value(),
            "CONSTRAINT_VIOLATION",
            "The request conflicts with existing data.",
            request.getRequestURI(),
            CorrelationId.current());

        return ResponseEntity.status(HttpStatus.CONFLICT).body(body);
    }

    /**
     * An outbound HTTP call could not reach the service it was addressed to, or
     * reached it and got no answer in time. Spring wraps BOTH in one
     * ResourceAccessException, so the cause is what distinguishes them.
     *
     * WITHOUT THIS HANDLER THE CATCH-ALL BELOW CLAIMS IT AND REPORTS 500
     * INTERNAL_ERROR -- this service telling the caller that IT is broken, when in
     * fact something it depends on is. The distinction is not cosmetic: 503 and 504
     * are retryable and 500 is not, so during a rolling update every in-flight
     * request became a permanent error instead of a transient one (TASK-218).
     *
     * MATCHING ON ResourceAccessException IS THE WHOLE POINT. @ExceptionHandler
     * matches the THROWN type and never the cause, so a handler declared for
     * ConnectException -- the obvious thing to write, and what the stack trace
     * suggests -- would compile, read correctly, and never fire.
     *
     * The message is fixed rather than taken from the exception: ex.getMessage()
     * names the downstream URL, and publishing that to a client is the internal
     * topology leak v11.63 removed from the 401 challenge. The URL is logged.
     */
    @ExceptionHandler(ResourceAccessException.class)
    public ResponseEntity<ErrorResponse> handleUpstreamIo(ResourceAccessException ex,
                                                          HttpServletRequest request) {
        Throwable cause = ex.getCause();
        HttpStatus status;
        String code;
        String message;

        if (cause instanceof SocketTimeoutException) {
            // The connection was ACCEPTED and no response arrived. The request may
            // well have been carried out, so this is deliberately not reported as
            // 'unavailable' -- a caller that retries a non-idempotent write on a 503
            // would do it twice.
            status = HttpStatus.GATEWAY_TIMEOUT;
            code = "UPSTREAM_TIMEOUT";
            message = "A service this request depends on did not answer in time.";
        } else if (cause instanceof ConnectException
                || cause instanceof UnknownHostException
                || cause instanceof NoRouteToHostException) {
            // Nothing accepted the connection, so nothing was carried out.
            status = HttpStatus.SERVICE_UNAVAILABLE;
            code = "UPSTREAM_UNAVAILABLE";
            message = "A service this request depends on is unavailable.";
        } else {
            // An I/O failure of a kind not enumerated here. Keep the catch-all's
            // verdict rather than guess at a retryable one: calling an unknown
            // failure retryable is the expensive direction to be wrong in.
            return handleUnexpected(ex, request);
        }

        log.warn("{} at {}: {}", code, request.getRequestURI(), ex.getMessage());

        ErrorResponse body = ErrorResponse.of(
            status.value(),
            code,
            message,
            request.getRequestURI(),
            CorrelationId.current());

        return ResponseEntity.status(status).body(body);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleUnexpected(Exception ex,
                                                          HttpServletRequest request) {
        log.error("Unhandled exception at {}", request.getRequestURI(), ex);

        ErrorResponse body = ErrorResponse.of(
            HttpStatus.INTERNAL_SERVER_ERROR.value(),
            "INTERNAL_ERROR",
            "An unexpected error occurred.",
            request.getRequestURI(),
            CorrelationId.current());

        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(body);
    }

    /** Overridden rather than declared, so field details survive the parent's handling. */
    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException ex,
                                                                  HttpHeaders headers,
                                                                  HttpStatusCode status,
                                                                  WebRequest request) {
        String uri = uriOf(request);

        List<ErrorResponse.FieldError> fields = ex.getBindingResult()
            .getFieldErrors()
            .stream()
            .map(this::toFieldError)
            .toList();

        log.warn("Validation failed at {}: {} field(s)", uri, fields.size());

        ErrorResponse body = ErrorResponse.withFieldErrors(
            HttpStatus.BAD_REQUEST.value(),
            "VALIDATION_FAILED",
            "One or more fields are invalid.",
            uri,
            CorrelationId.current(),
            fields);

        return new ResponseEntity<>(body, headers, HttpStatus.BAD_REQUEST);
    }

    /** Every exception the parent handles funnels through here, so all of them
     *  come back in the ErrorResponse shape rather than as a ProblemDetail. */
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception ex,
                                                             Object body,
                                                             HttpHeaders headers,
                                                             HttpStatusCode statusCode,
                                                             WebRequest request) {
        String uri = uriOf(request);
        HttpStatus status = HttpStatus.valueOf(statusCode.value());

        log.warn("{} at {}: {}", status, uri, ex.getMessage());

        ErrorResponse error = ErrorResponse.of(
            status.value(),
            codeFor(ex, status),
            messageFor(status),
            uri,
            CorrelationId.current());

        return new ResponseEntity<>(error, headers, status);
    }

    private String codeFor(Exception ex, HttpStatus status) {
        if (ex instanceof HttpMessageNotReadableException) {
            return "MALFORMED_REQUEST";
        }
        if (ex instanceof NoHandlerFoundException) {
            return "ENDPOINT_NOT_FOUND";
        }
        return status.name();
    }

    /** Deliberately generic — the framework's own message can quote the payload. */
    private String messageFor(HttpStatus status) {
        return switch (status) {
            case BAD_REQUEST -> "The request could not be processed as sent.";
            case METHOD_NOT_ALLOWED -> "That method is not supported for this endpoint.";
            case UNSUPPORTED_MEDIA_TYPE -> "That content type is not supported.";
            case NOT_FOUND -> "No endpoint matches that path.";
            default -> status.getReasonPhrase();
        };
    }

    private String uriOf(WebRequest request) {
        if (request instanceof ServletWebRequest servletRequest) {
            return servletRequest.getRequest().getRequestURI();
        }
        return request.getDescription(false);
    }

    private ErrorResponse.FieldError toFieldError(FieldError source) {
        return new ErrorResponse.FieldError(source.getField(), source.getDefaultMessage());
    }
}
