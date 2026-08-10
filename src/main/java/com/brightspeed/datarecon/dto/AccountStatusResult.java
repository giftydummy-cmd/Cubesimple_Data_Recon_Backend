package com.brightspeed.datarecon.dto;

import java.util.List;
import java.util.Map;

/**
 * The OM vs C360 vs BRIM account-status section of a {@code /check-bans} response.
 *
 * <p>{@code data} holds only the accounts whose status differs between the three systems, as the
 * source rows verbatim (keys are the real BigQuery column names, ordered as {@code columns}).
 * Accounts whose statuses agree are never included.
 *
 * @param mismatches number of accounts with a status mismatch (size of {@code data})
 * @param banColumn  which key in {@code data} holds the BAN
 * @param columns    column names of the account-status table, in schema order
 * @param data       one row per mismatched account
 * @param message    human-readable summary, e.g. "2 accounts have an account status mismatch..."
 */
public record AccountStatusResult(
        int mismatches,
        String banColumn,
        List<String> columns,
        List<Map<String, Object>> data,
        String message) {
}
