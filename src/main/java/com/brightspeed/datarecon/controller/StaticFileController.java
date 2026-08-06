package com.brightspeed.datarecon.controller;

import com.brightspeed.datarecon.dto.ErrorResponse;
import com.brightspeed.datarecon.util.HttpUtil;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * Serves the built frontend so the whole app can run from one origin
 * ({@code java -jar ...} then open http://localhost:8787).
 *
 * <p>Only mounted when the configured directory exists; during development you would normally use
 * the Vite dev server and its {@code /api} proxy instead.
 */
public final class StaticFileController implements HttpHandler {

    private static final Logger log = LoggerFactory.getLogger(StaticFileController.class);

    private static final Map<String, String> CONTENT_TYPES = Map.ofEntries(
            Map.entry("html", "text/html; charset=utf-8"),
            Map.entry("js", "text/javascript; charset=utf-8"),
            Map.entry("mjs", "text/javascript; charset=utf-8"),
            Map.entry("jsx", "text/javascript; charset=utf-8"),
            Map.entry("css", "text/css; charset=utf-8"),
            Map.entry("json", "application/json; charset=utf-8"),
            Map.entry("svg", "image/svg+xml"),
            Map.entry("png", "image/png"),
            Map.entry("jpg", "image/jpeg"),
            Map.entry("jpeg", "image/jpeg"),
            Map.entry("gif", "image/gif"),
            Map.entry("ico", "image/x-icon"),
            Map.entry("woff", "font/woff"),
            Map.entry("woff2", "font/woff2"),
            Map.entry("map", "application/json; charset=utf-8"),
            Map.entry("txt", "text/plain; charset=utf-8"));

    private final Path root;

    public StaticFileController(Path root) {
        this.root = root.toAbsolutePath().normalize();
    }

    @Override
    public void handle(HttpExchange exchange) throws IOException {
        try {
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())
                    && !"HEAD".equalsIgnoreCase(exchange.getRequestMethod())) {
                HttpUtil.writeJson(exchange, 405, ErrorResponse.of(
                        "Static assets only accept GET.", "METHOD_NOT_ALLOWED"));
                return;
            }

            String requestPath = exchange.getRequestURI().getPath();
            Path target = resolve(requestPath);

            // Single-page-app fallback: unknown paths render index.html.
            if (target == null || !Files.isRegularFile(target)) {
                target = root.resolve("index.html");
            }
            if (!Files.isRegularFile(target)) {
                HttpUtil.writeJson(exchange, 404, ErrorResponse.of(
                        "No frontend build found at " + root + ". Run 'npm run build' in the Frontend folder.",
                        "NOT_FOUND"));
                return;
            }

            byte[] body = Files.readAllBytes(target);
            HttpUtil.writeBytes(exchange, 200, contentType(target), body);

        } catch (IOException e) {
            log.warn("Failed to serve static path {}", exchange.getRequestURI(), e);
            HttpUtil.writeJson(exchange, 500, ErrorResponse.of("Could not read the requested asset.",
                    "INTERNAL_ERROR"));
        } finally {
            exchange.close();
        }
    }

    /** Resolves inside {@code root} only; anything that escapes it returns null. */
    private Path resolve(String requestPath) {
        String relative = requestPath.startsWith("/") ? requestPath.substring(1) : requestPath;
        if (relative.isEmpty()) {
            relative = "index.html";
        }
        Path candidate = root.resolve(relative).normalize();
        return candidate.startsWith(root) ? candidate : null;
    }

    private static String contentType(Path path) {
        String name = path.getFileName().toString();
        int dot = name.lastIndexOf('.');
        String ext = dot < 0 ? "" : name.substring(dot + 1).toLowerCase();
        return CONTENT_TYPES.getOrDefault(ext, "application/octet-stream");
    }
}
