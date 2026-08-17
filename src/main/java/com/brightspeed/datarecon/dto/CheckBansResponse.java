package com.brightspeed.datarecon.dto;

import java.util.List;

/**
 * Body of a successful {@code POST /check-bans}.
 *
 * <p>{@code issues} carries one section per discrepancy type, holding only the rows that raised it.
 * Rows where all three rules pass are counted in {@code cleanRows} and are never serialised, so a
 * fully reconciled account cannot leak into the UI.
 *
 * <p>Because the backend is schema-agnostic, each row inside a group is the source row verbatim:
 * keys are the real BigQuery column names, ordered as {@code columns}. {@code banColumn} tells the
 * frontend which of those keys holds the account number.
 *
 * @param totalScanned  unique BANs the caller asked about
 * @param totalIssues   issue rows summed across every group; a row raising two issues counts twice
 * @param affectedBans  distinct BANs with at least one issue
 * @param cleanRows     rows suppressed because all three rules passed
 * @param rowsReturned  rows BigQuery actually matched (a BAN can have many product/feature rows)
 * @param missingBans   requested BANs with no row in the table at all
 * @param banColumn     which key in each row holds the BAN
 * @param columns       every column of the table, in schema order, for the "show all" view
 * @param issues        one section per issue type; types with no findings are omitted
 * @param message       human-readable summary; "No discrepancies found." when nothing was raised
 */
public record CheckBansResponse(
        int totalScanned,
        int totalIssues,
        int affectedBans,
        int cleanRows,
        int rowsReturned,
        List<String> missingBans,
        String banColumn,
        List<String> columns,
        List<IssueGroup> issues,
        String sql,
        String jobId,
        long elapsedMs,
        boolean truncated,
        String message) {
}
