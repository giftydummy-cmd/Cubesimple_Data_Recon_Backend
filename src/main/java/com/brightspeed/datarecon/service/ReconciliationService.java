package com.brightspeed.datarecon.service;

import com.brightspeed.datarecon.dto.CheckBansResponse;

import java.util.List;

/**
 * The reconciliation use-case exposed to the web layer: check a list of BANs against BigQuery and
 * return only the rows that raise one of the three issues.
 */
public interface ReconciliationService {

    /**
     * Normalises and validates the requested BANs, fetches their rows from BigQuery, applies the
     * three issue rules to each row, and returns <em>only</em> the rows that raised at least one.
     */
    CheckBansResponse check(List<String> requestedBans);

    /** Human-readable description of the three active rules, used by the health endpoint. */
    String issueRules();
}
