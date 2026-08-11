package com.brightspeed.datarecon.service;

import com.brightspeed.datarecon.dto.CheckBansResponse;

import java.util.List;

/**
 * The reconciliation use-case exposed to the web layer: check a list of BANs against BigQuery and
 * return only the discrepancies.
 */
public interface ReconciliationService {

    /**
     * Normalises and validates the requested BANs, fetches their rows from BigQuery, classifies
     * each row by its Verdict, and returns <em>only</em> the discrepancies.
     */
    CheckBansResponse check(List<String> requestedBans);

    /** Human-readable description of the active verdict rule, used by the health endpoint. */
    String verdictRule();
}
