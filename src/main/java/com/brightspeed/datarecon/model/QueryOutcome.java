package com.brightspeed.datarecon.model;

import java.util.List;
import java.util.Map;

/**
 * Everything the repository learned from one BigQuery job: the rows, the schema behind them, and
 * enough job metadata to debug a slow or surprising result.
 *
 * @param columns   column names in schema order
 * @param rows      one map per result row, keyed by column name
 * @param sql       the exact SQL that was submitted (parameters are shown as {@code @bans})
 * @param jobId     BigQuery job id, for cross-referencing in the Cloud console
 * @param elapsedMs wall-clock duration of the call
 * @param truncated true when more rows existed than {@code query.maxRows} allowed us to read
 */
public record QueryOutcome(
        List<String> columns,
        List<Map<String, Object>> rows,
        String sql,
        String jobId,
        long elapsedMs,
        boolean truncated) {

    public QueryOutcome {
        columns = List.copyOf(columns);
        rows = List.copyOf(rows);
    }
}
