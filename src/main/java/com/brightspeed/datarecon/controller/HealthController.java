package com.brightspeed.datarecon.controller;

import com.brightspeed.datarecon.config.AppConfig;
import com.brightspeed.datarecon.service.ReconciliationService;
import com.sun.net.httpserver.HttpExchange;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code GET /health} — confirms the process is up and echoes the active BigQuery wiring, which is
 * usually the fastest way to diagnose "why is it returning nothing?".
 */
public final class HealthController extends BaseHandler {

    private final AppConfig config;
    private final ReconciliationService service;
    private final Instant startedAt;
    private final String bigQueryStatus;

    public HealthController(AppConfig config, ReconciliationService service, Instant startedAt,
                            String bigQueryStatus, List<String> allowedOrigins) {
        super(allowedOrigins, List.of("GET"));
        this.config = config;
        this.service = service;
        this.startedAt = startedAt;
        this.bigQueryStatus = bigQueryStatus;
    }

    @Override
    protected Object process(HttpExchange exchange) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", "UP");
        body.put("uptimeSeconds", Duration.between(startedAt, Instant.now()).toSeconds());
        body.put("bigQuery", bigQueryStatus);
        body.put("table", config.projectId() + "." + config.dataset() + "." + config.table());
        body.put("location", config.location());
        body.put("banColumn", config.banColumn());
        body.put("banMatchMode", config.banMatchMode().name());
        body.put("verdictColumn", config.verdictColumn());
        body.put("verdictRule", service.verdictRule());
        body.put("javaVersion", Runtime.version().toString());
        return body;
    }
}
