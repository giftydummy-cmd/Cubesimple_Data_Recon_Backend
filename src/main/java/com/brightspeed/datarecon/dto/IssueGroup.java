package com.brightspeed.datarecon.dto;

import java.util.List;
import java.util.Map;

/**
 * One issue section of a {@code /check-bans} response: every row that raised this particular
 * discrepancy, plus the metadata the console renders the section header from.
 *
 * <p>A row that raises two issues appears in two groups. That is deliberate — the operator is
 * looking at "which accounts have this problem", and an account with two problems has to show up
 * under both.
 *
 * <p>{@code data} holds the source rows: keys are the real BigQuery column names, so the frontend
 * needs no schema knowledge. The one added key is {@code _issues}, the codes of every issue that
 * row raised — that is how a row listed here can also say "and it has these other problems too".
 * {@code columns} is the compact subset worth showing by default; the full list lives at the top
 * level of the response.
 *
 * @param code        stable identifier, e.g. {@code FEATURE_CODE_MISMATCH}
 * @param title       heading for the card, e.g. "Feature code mismatch"
 * @param summary     one sentence explaining what the finding means
 * @param rule        the rule in terms of the real column names, e.g. {@code OM_Feature_Code ≠ BRIM_Feature_Code}
 * @param severity    {@code High} or {@code Medium}
 * @param columns     compact column subset for this issue, in schema order
 * @param rowCount    rows in {@code data}
 * @param banCount    distinct BANs across those rows — an account with ten bad features counts once
 * @param data        one entry per offending row
 */
public record IssueGroup(
        String code,
        String title,
        String summary,
        String rule,
        String severity,
        List<String> columns,
        int rowCount,
        int banCount,
        List<Map<String, Object>> data) {
}
