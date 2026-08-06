package com.brightspeed.datarecon;

import com.brightspeed.datarecon.config.AppConfig;
import com.brightspeed.datarecon.config.BigQueryClientFactory;
import com.brightspeed.datarecon.config.HttpServerFactory;
import com.brightspeed.datarecon.exception.ApiException;
import com.brightspeed.datarecon.repository.BigQueryRepository;
import com.brightspeed.datarecon.service.ReconciliationService;
import com.google.cloud.bigquery.BigQuery;
import com.sun.net.httpserver.HttpServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.concurrent.ExecutorService;

/**
 * Entry point. Builds the object graph by hand — with six classes, a DI container would cost more
 * than it saves.
 */
public final class Main {

    private static final Logger log = LoggerFactory.getLogger(Main.class);

    public static void main(String[] args) {
        Instant startedAt = Instant.now();

        try {
            AppConfig config = AppConfig.load();
            log.info("Data Recon backend starting\n{}", config.describe());

            BigQuery bigQuery = BigQueryClientFactory.create(config);
            BigQueryRepository repository = new BigQueryRepository(bigQuery, config);
            ReconciliationService service = new ReconciliationService(repository, config);

            String bigQueryStatus = verifyBigQuery(config, repository);

            HttpServer server = HttpServerFactory.create(config, service, startedAt, bigQueryStatus);
            Runtime.getRuntime().addShutdownHook(new Thread(() -> shutdown(server, config), "shutdown"));
            server.start();

            // Plain ASCII: the Windows console default code page mangles box-drawing characters.
            log.info("""

                    ============================================================
                     Data Recon backend is ready
                       POST  http://{}:{}/check-bans
                       GET   http://{}:{}/health
                     Started in {} ms
                    ============================================================""",
                    config.serverHost(), config.serverPort(),
                    config.serverHost(), config.serverPort(),
                    Instant.now().toEpochMilli() - startedAt.toEpochMilli());

        } catch (ApiException e) {
            // Configuration problems are the common case; print the fix, not a wall of stack.
            log.error("Startup failed: {}", e.getMessage());
            log.debug("Startup failure detail", e);
            System.exit(1);
        } catch (Exception e) {
            log.error("Startup failed unexpectedly", e);
            System.exit(1);
        }
    }

    /**
     * Runs one trivial query so credential, project and region mistakes surface at boot rather than
     * on the operator's first click. A failure here is logged but not fatal: the server still comes
     * up so {@code /health} can report what is wrong.
     */
    private static String verifyBigQuery(AppConfig config, BigQueryRepository repository) {
        if (!config.verifyOnStartup()) {
            return "NOT_VERIFIED (bigquery.verifyOnStartup=false)";
        }
        try {
            repository.verifyConnectivity();
            return "CONNECTED";
        } catch (RuntimeException e) {
            log.error("BigQuery connectivity check FAILED. The API will keep returning this error "
                    + "until it is fixed:\n  {}", e.getMessage());
            return "UNAVAILABLE: " + e.getMessage();
        }
    }

    private static void shutdown(HttpServer server, AppConfig config) {
        log.info("Shutting down (draining for up to {}s)...", config.serverStopDelaySeconds());
        server.stop(config.serverStopDelaySeconds());
        if (server.getExecutor() instanceof ExecutorService executor) {
            executor.shutdown();
        }
        log.info("Stopped.");
    }
}
