package com.brightspeed.datarecon.controller;

import com.brightspeed.datarecon.dto.ErrorResponse;
import com.brightspeed.datarecon.exception.ApiException;
import com.brightspeed.datarecon.util.HttpUtil;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.List;

/**
 * Shared plumbing for every endpoint: CORS, preflight, method checking, timing, and the single
 * place where an exception becomes an HTTP status plus a JSON body.
 */
public abstract class BaseHandler implements HttpHandler {

    private static final Logger log = LoggerFactory.getLogger(BaseHandler.class);

    private final List<String> allowedOrigins;
    private final List<String> allowedMethods;

    protected BaseHandler(List<String> allowedOrigins, List<String> allowedMethods) {
        this.allowedOrigins = allowedOrigins;
        this.allowedMethods = allowedMethods;
    }

    /** Implemented by each endpoint. Anything returned here is serialised as a 200 JSON body. */
    protected abstract Object process(HttpExchange exchange) throws IOException;

    @Override
    public final void handle(HttpExchange exchange) throws IOException {
        long started = System.nanoTime();
        String method = exchange.getRequestMethod();
        String path = exchange.getRequestURI().getPath();
        int status = 200;

        try {
            HttpUtil.applyCors(exchange, allowedOrigins);

            if ("OPTIONS".equalsIgnoreCase(method)) {
                exchange.sendResponseHeaders(204, -1);
                status = 204;
                return;
            }

            if (!allowedMethods.contains(method.toUpperCase())) {
                exchange.getResponseHeaders().set("Allow", String.join(", ", allowedMethods));
                status = 405;
                HttpUtil.writeJson(exchange, status, ErrorResponse.of(
                        method + " is not supported on " + path + ". Use " + String.join(" or ", allowedMethods) + ".",
                        "METHOD_NOT_ALLOWED"));
                return;
            }

            Object result = process(exchange);
            HttpUtil.writeJson(exchange, 200, result);

        } catch (ApiException e) {
            status = e.statusCode();
            // 5xx is our fault and deserves a stack trace; 4xx is the caller's and does not.
            if (status >= 500) {
                log.error("{} {} failed: {}", method, path, e.getMessage(), e);
            } else {
                log.warn("{} {} rejected: {}", method, path, e.getMessage());
            }
            safeWriteError(exchange, status, new ErrorResponse(e.getMessage(), e.code(), rootCauseOf(e)));

        } catch (Exception e) {
            status = 500;
            log.error("{} {} failed unexpectedly", method, path, e);
            safeWriteError(exchange, status, ErrorResponse.of(
                    "The backend hit an unexpected error: " + e.getMessage(), "INTERNAL_ERROR"));

        } finally {
            long ms = (System.nanoTime() - started) / 1_000_000L;
            log.info("{} {} -> {} ({} ms)", method, path, status, ms);
            exchange.close();
        }
    }

    /** The response may already be committed; never let error reporting mask the original failure. */
    private void safeWriteError(HttpExchange exchange, int status, ErrorResponse body) {
        try {
            HttpUtil.writeJson(exchange, status, body);
        } catch (IOException | RuntimeException e) {
            log.debug("Could not write error body (response likely already sent)", e);
        }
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
