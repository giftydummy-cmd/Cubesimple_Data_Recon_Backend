package com.brightspeed.datarecon.exception;

import com.brightspeed.datarecon.dto.ErrorResponse;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.List;

/**
 * The single place where an exception becomes an HTTP status plus a JSON {@link ErrorResponse} —
 * the role the old {@code BaseHandler} played, with the same status codes, error codes, messages
 * and logging policy.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<ErrorResponse> handleApiException(ApiException e, HttpServletRequest request) {
        int status = e.statusCode();
        // 5xx is our fault and deserves a stack trace; 4xx is the caller's and does not.
        if (status >= 500) {
            log.error("{} {} failed: {}", request.getMethod(), request.getRequestURI(), e.getMessage(), e);
        } else {
            log.warn("{} {} rejected: {}", request.getMethod(), request.getRequestURI(), e.getMessage());
        }
        return ResponseEntity.status(status)
                .body(new ErrorResponse(e.getMessage(), e.code(), rootCauseOf(e)));
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ErrorResponse> handleMethodNotSupported(HttpRequestMethodNotSupportedException e,
                                                                  HttpServletRequest request) {
        List<String> allowed = e.getSupportedHttpMethods() == null
                ? List.of()
                : e.getSupportedHttpMethods().stream().map(Object::toString).sorted().toList();
        return ResponseEntity.status(405)
                .header("Allow", String.join(", ", allowed))
                .body(ErrorResponse.of(
                        e.getMethod() + " is not supported on " + request.getRequestURI()
                                + ". Use " + String.join(" or ", allowed) + ".",
                        "METHOD_NOT_ALLOWED"));
    }

    /** Unknown path with no frontend build to fall back to. */
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ErrorResponse> handleNotFound(NoResourceFoundException e) {
        return ResponseEntity.status(404)
                .body(ErrorResponse.of("No resource at /" + e.getResourcePath() + ".", "NOT_FOUND"));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleUnexpected(Exception e, HttpServletRequest request) {
        log.error("{} {} failed unexpectedly", request.getMethod(), request.getRequestURI(), e);
        return ResponseEntity.status(500)
                .body(ErrorResponse.of(
                        "The backend hit an unexpected error: " + e.getMessage(), "INTERNAL_ERROR"));
    }

    private static String rootCauseOf(Throwable t) {
        Throwable cause = t.getCause();
        if (cause == null) {
            return null;
        }
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        return cause.getClass().getSimpleName() + ": " + cause.getMessage();
    }
}
