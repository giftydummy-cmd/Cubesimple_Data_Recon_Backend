package com.brightspeed.datarecon.util;

import com.brightspeed.datarecon.exception.ValidationException;
import com.sun.net.httpserver.HttpExchange;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** Small helpers over {@code com.sun.net.httpserver} so handlers stay readable. */
public final class HttpUtil {

    /** Hard cap on request bodies; a BAN list far beyond this is a mistake or an attack. */
    private static final int MAX_BODY_BYTES = 4 * 1024 * 1024;

    private HttpUtil() {
    }

    public static byte[] readBody(HttpExchange exchange) throws IOException {
        try (InputStream in = exchange.getRequestBody()) {
            byte[] bytes = in.readNBytes(MAX_BODY_BYTES + 1);
            if (bytes.length > MAX_BODY_BYTES) {
                throw new ValidationException("Request body exceeds the " + (MAX_BODY_BYTES / 1024 / 1024)
                        + " MB limit.");
            }
            return bytes;
        }
    }

    public static void writeJson(HttpExchange exchange, int status, Object payload) throws IOException {
        byte[] body = JsonUtil.toBytes(payload);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    public static void writeBytes(HttpExchange exchange, int status, String contentType, byte[] body)
            throws IOException {
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    public static void writeText(HttpExchange exchange, int status, String text) throws IOException {
        writeBytes(exchange, status, "text/plain; charset=utf-8", text.getBytes(StandardCharsets.UTF_8));
    }

    /** Applies CORS headers. Direct browser calls to :8787 need these; the Vite proxy does not. */
    public static void applyCors(HttpExchange exchange, List<String> allowedOrigins) {
        String origin = exchange.getRequestHeaders().getFirst("Origin");
        String allow = null;

        if (allowedOrigins.contains("*")) {
            allow = "*";
        } else if (origin != null && allowedOrigins.contains(origin)) {
            allow = origin;
            exchange.getResponseHeaders().set("Vary", "Origin");
        }

        if (allow != null) {
            exchange.getResponseHeaders().set("Access-Control-Allow-Origin", allow);
            exchange.getResponseHeaders().set("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
            exchange.getResponseHeaders().set("Access-Control-Allow-Headers", "Content-Type, Accept");
            exchange.getResponseHeaders().set("Access-Control-Max-Age", "600");
        }
    }
}
