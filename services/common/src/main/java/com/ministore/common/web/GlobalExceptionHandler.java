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
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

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
