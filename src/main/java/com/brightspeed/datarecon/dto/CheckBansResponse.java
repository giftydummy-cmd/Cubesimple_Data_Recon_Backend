package com.brightspeed.datarecon.dto;

import java.util.List;
import java.util.Map;

/**
 * Body of a successful {@code POST /check-bans}.
 *
 * <p>{@code data} carries only rows whose Verdict is NOT the healthy value. Healthy accounts are
 * counted in {@code totalHealthy} and are never serialised, so they cannot leak into the UI.
 *
 * <p>Because the backend is schema-agnostic, each entry in {@code data} is the source row verbatim:
 * keys are the real BigQuery column names, ordered as {@code columns}. {@code banColumn} and
 * {@code verdictColumn} tell the frontend which of those keys to treat specially.
 *
 * @param totalScanned       unique BANs the caller asked about
 * @param totalDiscrepancies rows returned in {@code data}
 * @param totalHealthy       rows suppressed because their verdict was the healthy value
 * @param rowsReturned       rows BigQuery actually matched (may exceed totalScanned if the table
 *                           holds more than one row per BAN)
 * @param missingBans        requested BANs with no matching row at all
 * @param message            human-readable summary; "No discrepancies found." when data is empty
 * @param accountStatus      OM vs C360 vs BRIM account-status mismatches for the same BANs;
 *                           null when the account-status check is disabled
 */
public record CheckBansResponse(
        int totalScanned,
        int totalDiscrepancies,
        int totalHealthy,
        int rowsReturned,
        List<String> missingBans,
        String banColumn,
        String verdictColumn,
        List<String> columns,
        List<Map<String, Object>> data,
        String sql,
        String jobId,
        long elapsedMs,
        boolean truncated,
        String message,
        AccountStatusResult accountStatus) {
}
