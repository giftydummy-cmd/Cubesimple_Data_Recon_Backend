package com.brightspeed.datarecon.controller;

import com.brightspeed.datarecon.dto.ErrorResponse;
import com.brightspeed.datarecon.dto.ResolveAccountStatusRequest;
import com.brightspeed.datarecon.dto.ResolveAccountStatusResponse;
import com.brightspeed.datarecon.service.AccountStatusSyncService;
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
 * {@code POST /api/resolve-account-status} — the Resolve button behind an OM vs C360 mismatch.
 *
 * <p>Request: {@code {"bans":["123"]}}<br>
 * Response: {@link ResolveAccountStatusResponse}, whose {@code message} reads "Flow triggered ..."
 * once ServiceNow has accepted the sync.
 *
 * <p>The body is read as raw bytes and parsed through {@link JsonUtil} so a malformed or empty
 * body produces the same 400 shape as {@code /check-bans}.
 */
@RestController
@RequestMapping("/api")
@Tag(name = "Reconciliation", description = "Check BANs against the BigQuery reconciliation table")
public class AccountStatusSyncController {

    private final AccountStatusSyncService service;

    public AccountStatusSyncController(AccountStatusSyncService service) {
        this.service = service;
    }

    @Operation(
            summary = "Resolve an OM vs C360 account status mismatch",
            description = "Re-checks each account's OM and C360 status in BigQuery and, for the ones "
                    + "that genuinely disagree, calls the ServiceNow om_c360_sync API so C360 is "
                    + "rewritten to match OM. Accounts already in sync are skipped, not re-triggered. "
                    + "A failure on one BAN does not stop the others: the call still returns 200 and "
                    + "the per-BAN outcome is in results[].",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    required = true,
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ResolveAccountStatusRequest.class),
                            examples = @ExampleObject(value = "{\"bans\":[\"123\"]}"))))
    @ApiResponse(responseCode = "200", description = "Per-BAN sync outcome",
            content = @Content(schema = @Schema(implementation = ResolveAccountStatusResponse.class)))
    @ApiResponse(responseCode = "400", description = "Invalid request (empty body, malformed JSON, no BANs, unsafe BAN)",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "502", description = "ServiceNow or BigQuery was unreachable, failed, or timed out",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "503", description = "No ServiceNow instance is configured on this backend",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @PostMapping("/resolve-account-status")
    public ResolveAccountStatusResponse resolve(@RequestBody(required = false) byte[] body) {
        ResolveAccountStatusRequest request = JsonUtil.parse(body, ResolveAccountStatusRequest.class);
        return service.resolve(request.bans());
    }
}
