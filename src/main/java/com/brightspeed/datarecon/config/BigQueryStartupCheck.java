package com.brightspeed.datarecon.config;

import com.brightspeed.datarecon.repository.BigQueryRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Instant;

/**
 * Runs one trivial query at startup so credential, project and region mistakes surface at boot
 * rather than on the operator's first click. A failure here is logged but not fatal: the server
 * still comes up so {@code /health} can report what is wrong.
 *
 * <p>This is the {@code verifyBigQuery} step that used to live in {@code Main}; the resulting
 * status string and the startup instant are exposed for the health endpoint.
 */
@Component
public class BigQueryStartupCheck {

    private static final Logger log = LoggerFactory.getLogger(BigQueryStartupCheck.class);

    private final Instant startedAt = Instant.now();
    private final String bigQueryStatus;

    public BigQueryStartupCheck(AppConfig config, BigQueryRepository repository) {
        this.bigQueryStatus = verify(config, repository);
    }

    private static String verify(AppConfig config, BigQueryRepository repository) {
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

    public Instant startedAt() {
        return startedAt;
    }

    public String bigQueryStatus() {
        return bigQueryStatus;
    }
}
