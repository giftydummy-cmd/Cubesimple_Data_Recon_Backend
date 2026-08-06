package com.brightspeed.datarecon.config;

import com.brightspeed.datarecon.controller.BanCheckController;
import com.brightspeed.datarecon.controller.HealthController;
import com.brightspeed.datarecon.controller.StaticFileController;
import com.brightspeed.datarecon.exception.ConfigurationException;
import com.brightspeed.datarecon.service.ReconciliationService;
import com.sun.net.httpserver.HttpServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.BindException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

/** Wires the JDK's built-in {@link HttpServer} to the controllers. No Spring, no servlet container. */
public final class HttpServerFactory {

    private static final Logger log = LoggerFactory.getLogger(HttpServerFactory.class);

    private HttpServerFactory() {
    }

    public static HttpServer create(AppConfig config, ReconciliationService service, Instant startedAt,
                                    String bigQueryStatus) {
        HttpServer server;
        try {
            server = HttpServer.create(new InetSocketAddress(config.serverHost(), config.serverPort()), 0);
        } catch (BindException e) {
            throw new ConfigurationException("Port " + config.serverPort() + " on " + config.serverHost()
                    + " is already in use. Stop the other process or set server.port to a free port.", e);
        } catch (IOException e) {
            throw new ConfigurationException("Could not start the HTTP server on "
                    + config.serverHost() + ":" + config.serverPort(), e);
        }

        List<String> origins = config.corsAllowedOrigins();
        BanCheckController banCheck = new BanCheckController(service, origins);
        HealthController health = new HealthController(config, service, startedAt, bigQueryStatus, origins);

        // Both the bare paths (spec) and /api-prefixed aliases (so the existing Vite proxy works).
        server.createContext("/check-bans", banCheck);
        server.createContext("/api/check-bans", banCheck);
        server.createContext("/health", health);
        server.createContext("/api/health", health);

        Path staticRoot = Path.of(config.staticDir()).toAbsolutePath().normalize();
        if (Files.isDirectory(staticRoot)) {
            server.createContext("/", new StaticFileController(staticRoot));
            log.info("Serving the frontend build from {}", staticRoot);
        } else {
            log.info("No frontend build at {} — API-only mode (use the Vite dev server at :5173)", staticRoot);
        }

        server.setExecutor(newExecutor(config.serverThreads()));
        return server;
    }

    private static ExecutorService newExecutor(int threads) {
        ThreadFactory factory = new ThreadFactory() {
            private final AtomicInteger counter = new AtomicInteger(1);

            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "http-" + counter.getAndIncrement());
                t.setDaemon(false);
                return t;
            }
        };
        return Executors.newFixedThreadPool(threads, factory);
    }
}
