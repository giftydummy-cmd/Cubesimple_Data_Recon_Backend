package com.brightspeed.datarecon.controller;

import com.brightspeed.datarecon.dto.CheckBansRequest;
import com.brightspeed.datarecon.dto.CheckBansResponse;
import com.brightspeed.datarecon.service.ReconciliationService;
import com.brightspeed.datarecon.util.HttpUtil;
import com.brightspeed.datarecon.util.JsonUtil;
import com.sun.net.httpserver.HttpExchange;

import java.io.IOException;
import java.util.List;

/**
 * {@code POST /check-bans} — the one endpoint the UI needs.
 *
 * <p>Request: {@code {"bans":["BAN001","BAN002"]}}<br>
 * Response: {@link CheckBansResponse}, whose {@code data} array holds discrepancies only.
 */
public final class BanCheckController extends BaseHandler {

    private final ReconciliationService service;

    public BanCheckController(ReconciliationService service, List<String> allowedOrigins) {
        super(allowedOrigins, List.of("POST"));
        this.service = service;
    }

    @Override
    protected Object process(HttpExchange exchange) throws IOException {
        byte[] body = HttpUtil.readBody(exchange);
        CheckBansRequest request = JsonUtil.parse(body, CheckBansRequest.class);
        return service.check(request.bans());
    }
}
