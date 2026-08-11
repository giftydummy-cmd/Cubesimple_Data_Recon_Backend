package com.brightspeed.datarecon.dto;

import java.util.List;

/**
 * Reply to {@code POST /api/resolve-account-status}.
 *
 * <p>A partial failure inside a batch is <em>not</em> an HTTP error: the response is still 200 and
 * the per-BAN outcome lives in {@code results}, so the console can mark the accounts that worked
 * as resolved and leave the rest pending. Only a request that could not be attempted at all
 * (no BANs, ServiceNow not configured) becomes a 4xx/5xx.
 *
 * @param requested how many distinct BANs were asked for
 * @param triggered how many sync flows ServiceNow accepted
 * @param skipped   how many needed no action (already in sync, or not in the status table)
 * @param failed    how many could not be started
 * @param results   one entry per requested BAN, in request order
 * @param message   human-readable summary, e.g. "Flow triggered for 1 BAN."
 */
public record ResolveAccountStatusResponse(
        int requested,
        int triggered,
        int skipped,
        int failed,
        List<BanSyncResult> results,
        String message) {
}
