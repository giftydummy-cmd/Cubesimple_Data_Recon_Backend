package com.brightspeed.datarecon;

import com.brightspeed.datarecon.config.AppConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.springframework.context.event.EventListener;

/**
 * Spring Boot entry point. The object graph formerly wired by hand in {@code Main} is now built by
 * the Spring container; the beans themselves (config, BigQuery client, repository, service) carry
 * the exact same construction logic as before.
 */
@SpringBootApplication
public class DataReconApplication {

    private static final Logger log = LoggerFactory.getLogger(DataReconApplication.class);

    public static void main(String[] args) {
        SpringApplication.run(DataReconApplication.class, args);
    }

    /** Same "ready" banner the pre-Spring app printed once the server was listening. */
    @EventListener
    public void onReady(ApplicationReadyEvent event) {
        AppConfig config = event.getApplicationContext().getBean(AppConfig.class);
        int port = event.getApplicationContext() instanceof WebServerApplicationContext web
                ? web.getWebServer().getPort()
                : config.serverPort();

        // Plain ASCII: the Windows console default code page mangles box-drawing characters.
        log.info("""

                ============================================================
                 Data Recon backend is ready
                   POST  http://{}:{}/api/check-bans
                   POST  http://{}:{}/api/resolve-account-status
                   GET   http://{}:{}/health
                 ServiceNow OM->C360 sync: {}
                ============================================================""",
                config.serverHost(), port,
                config.serverHost(), port,
                config.serverHost(), port,
                config.serviceNowConfigured() ? config.serviceNowSyncUrl("{ban}") : "DISABLED (not configured)");
    }
}
