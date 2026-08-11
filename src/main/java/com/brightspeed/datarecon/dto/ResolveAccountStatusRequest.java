package com.brightspeed.datarecon.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/**
 * Body of {@code POST /api/resolve-account-status}: the accounts whose C360 status should be
 * brought into line with OM.
 *
 * <p>{@code bans} is a list so the console can resolve a whole issue group in one request; the
 * single-row Resolve button simply sends a list of one.
 *
 * @param bans account numbers to sync, as typed — trimming and de-duplication happen server-side
 */
@Schema(description = "Accounts whose C360 status should be re-synced from OM via ServiceNow")
public record ResolveAccountStatusRequest(
        @Schema(example = "[\"123\"]") List<String> bans) {
}
