package com.brightspeed.datarecon.controller;

import com.brightspeed.datarecon.dto.CheckBansRequest;
import com.brightspeed.datarecon.dto.CheckBansResponse;
import com.brightspeed.datarecon.dto.ErrorResponse;
import com.brightspeed.datarecon.service.ReconciliationService;
import com.brightspeed.datarecon.util.JsonUtil;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code POST /check-bans} — the one endpoint the UI needs.
 *
 * <p>Request: {@code {"bans":["BAN001","BAN002"]}}<br>
 * Response: {@link CheckBansResponse}, whose {@code issues} array holds one section per
 * discrepancy type and carries offending rows only.
 *
 * <p>The body is taken as raw bytes and parsed through {@link JsonUtil} so an empty or malformed
 * body produces the exact same 400 messages as before the Spring Boot migration.
 */
@RestController
@RequestMapping("/api")
@Tag(name = "Reconciliation", description = "Check BANs against the BigQuery reconciliation table")
public class BanCheckController {

    private final ReconciliationService service;

    public BanCheckController(ReconciliationService service) {
        this.service = service;
    }

    @Operation(
            summary = "Check BANs for reconciliation discrepancies",
            description = "Applies three rules to every row — product ID mismatch, feature code "
                    + "state mismatch and feature code mismatch — and returns only the rows that "
                    + "raised at least one, grouped by issue. A row can raise more than one issue "
                    + "and is then listed under each. Rows passing all three are counted in "
                    + "cleanRows and never returned.",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    required = true,
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = CheckBansRequest.class),
                            examples = @ExampleObject(value = "{\"bans\":[\"BAN001\",\"BAN002\"]}"))))
    @ApiResponse(responseCode = "200", description = "Reconciliation result (discrepancies only)",
            content = @Content(schema = @Schema(implementation = CheckBansResponse.class)))
    @ApiResponse(responseCode = "400", description = "Invalid request (empty body, malformed JSON, no BANs, too many BANs)",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "500", description = "Configuration error (wrong column names, bad credentials)",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "502", description = "BigQuery rejected, failed, or timed out on the query",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @PostMapping("/check-bans")
    public CheckBansResponse checkBans(@RequestBody(required = false) byte[] body) {
        CheckBansRequest request = JsonUtil.parse(body, CheckBansRequest.class);
        return service.check(request.bans());
    }
}
