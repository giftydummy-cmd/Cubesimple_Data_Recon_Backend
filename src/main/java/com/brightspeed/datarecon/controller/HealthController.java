package com.brightspeed.datarecon.controller;

import com.brightspeed.datarecon.config.AppConfig;
import com.brightspeed.datarecon.config.BigQueryStartupCheck;
import com.brightspeed.datarecon.repository.BigQueryRepository;
import com.brightspeed.datarecon.service.ReconciliationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code GET /health} — confirms the process is up and echoes the active BigQuery wiring, which is
 * usually the fastest way to diagnose "why is it returning nothing?".
 */
@RestController
@Tag(name = "Health", description = "Process status and active BigQuery wiring")
public class HealthController {

    private final AppConfig config;
    private final ReconciliationService service;
    private final BigQueryStartupCheck startupCheck;

    public HealthController(AppConfig config, ReconciliationService service,
                            BigQueryStartupCheck startupCheck) {
        this.config = config;
        this.service = service;
        this.startupCheck = startupCheck;
    }

    @Operation(summary = "Health check",
            description = "Confirms the process is up, reports BigQuery connectivity from the "
                    + "startup probe, and echoes the active queries, their source tables, and the "
                    + "column/verdict configuration.")
    @GetMapping({"/health", "/api/health"})
    public Map<String, Object> health() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", "UP");
        body.put("uptimeSeconds", Duration.between(startupCheck.startedAt(), Instant.now()).toSeconds());
        body.put("bigQuery", startupCheck.bigQueryStatus());
        // No recon table is read any more: both checks query the warehouse live. Listing the
        // source tables here is what turns an "access denied" into an actionable ticket.
        body.put("billingProject", config.projectId());
        body.put("queries", List.of("sql/product_feature_recon.sql", "sql/account_status_recon.sql"));
        body.put("sourceTables", BigQueryRepository.sourceTables());
        body.put("location", config.location());
        body.put("banColumn", config.banColumn());
        body.put("banMatchMode", config.banMatchMode().name());
        body.put("verdictColumn", config.verdictColumn());
        body.put("verdictRule", service.verdictRule());
        // Whether Resolve can do anything is the second-most-asked question after "is it up?".
        body.put("serviceNow", config.serviceNowConfigured()
                ? config.serviceNowSyncUrl("{ban}")
                : "not configured");
        body.put("javaVersion", Runtime.version().toString());
        return body;
    }
}
