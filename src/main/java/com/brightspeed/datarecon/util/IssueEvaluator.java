package com.brightspeed.datarecon.util;

import com.brightspeed.datarecon.config.AppConfig;
import com.brightspeed.datarecon.model.IssueType;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The three reconciliation rules, in one place. Every rule reads a single row of
 * {@code bigquery.table} and answers one question, so a row can raise none, one, two or all three
 * issues and is reported under each one it raises.
 *
 * <ol>
 *   <li><b>Product ID mismatch</b> — the status column does not say "Match Found".</li>
 *   <li><b>Feature code state mismatch</b> — the OM feature state and the BRIM feature state
 *       differ.</li>
 *   <li><b>Feature code mismatch</b> — the OM feature code and the BRIM feature code differ.</li>
 * </ol>
 *
 * <p><b>Comparisons are case-insensitive and whitespace-trimmed.</b> This is not a nicety: the two
 * systems spell the same state differently — OM writes {@code Active} into {@code FC_Status_Clean}
 * while BRIM writes {@code ACTIVE} into {@code Brim_FC_State} — so a literal comparison flags
 * every single row in the table as a state mismatch.
 *
 * <p>An empty value on one side and a real value on the other <em>is</em> a mismatch: BRIM not
 * carrying the feature OM provisioned is exactly the discrepancy this console exists to surface.
 * Two empty values are not a mismatch — there is nothing to disagree about.
 */
public final class IssueEvaluator {

    /**
     * Extra columns shown in an issue's compact table because they explain <em>why</em> the rule
     * fired. Purely cosmetic — anything not present in the table is silently dropped — so these
     * are constants rather than another six configuration knobs.
     */
    private static final List<String> PRODUCT_CONTEXT =
            List.of("Service_Indentifier", "OM_Product_ID", "BRIM_Product_ID", "Match_Source");
    private static final List<String> FEATURE_STATE_CONTEXT =
            List.of("Feature_Name", "OM_Feature_Code", "FC_State");
    private static final List<String> FEATURE_CODE_CONTEXT =
            List.of("Feature_Name", "BRIM_Feature_Description", "Data_Source_Match");

    private final AppConfig config;

    public IssueEvaluator(AppConfig config) {
        this.config = config;
    }

    /**
     * Every issue this row raises, in {@link IssueType} declaration order.
     *
     * @return an empty list when the row is clean, in which case it is never sent to the frontend
     */
    public List<IssueType> evaluate(Map<String, Object> row) {
        List<IssueType> issues = new ArrayList<>(3);

        if (!canon(row.get(config.statusColumn())).equals(canon(config.statusMatchValue()))) {
            issues.add(IssueType.PRODUCT_ID_MISMATCH);
        }
        if (!canon(row.get(config.fcStatusColumn())).equals(canon(row.get(config.brimFcStateColumn())))) {
            issues.add(IssueType.FEATURE_CODE_STATE_MISMATCH);
        }
        if (!canon(row.get(config.omFeatureCodeColumn())).equals(canon(row.get(config.brimFeatureCodeColumn())))) {
            issues.add(IssueType.FEATURE_CODE_MISMATCH);
        }
        return issues;
    }

    /**
     * The rule as a sentence naming the real columns, shown on the issue card and at /health.
     *
     * <p>Plain ASCII ({@code !=}, not {@code ≠}): this string is read from a Windows terminal via
     * /health as often as it is read in the browser, and that console's default code page mangles
     * anything outside it.
     */
    public String ruleFor(IssueType type) {
        return switch (type) {
            case PRODUCT_ID_MISMATCH ->
                    config.statusColumn() + " is not \"" + config.statusMatchValue() + "\"";
            case FEATURE_CODE_STATE_MISMATCH ->
                    config.fcStatusColumn() + " != " + config.brimFcStateColumn() + " (case-insensitive)";
            case FEATURE_CODE_MISMATCH ->
                    config.omFeatureCodeColumn() + " != " + config.brimFeatureCodeColumn() + " (case-insensitive)";
        };
    }

    /**
     * Columns for an issue's compact table: the BAN, the two columns the rule compared, and a
     * little context. Ordered, de-duplicated, and filtered to what the table actually has — the
     * full row is always one "Show all columns" click away.
     *
     * @param available the queried table's real columns, in schema order
     */
    public List<String> compactColumnsFor(IssueType type, List<String> available) {
        LinkedHashSet<String> wanted = new LinkedHashSet<>();
        wanted.add(config.banColumn());
        switch (type) {
            case PRODUCT_ID_MISMATCH -> {
                wanted.addAll(PRODUCT_CONTEXT);
                wanted.add(config.statusColumn());
            }
            case FEATURE_CODE_STATE_MISMATCH -> {
                wanted.addAll(FEATURE_STATE_CONTEXT);
                wanted.add(config.fcStatusColumn());
                wanted.add(config.brimFcStateColumn());
            }
            case FEATURE_CODE_MISMATCH -> {
                wanted.addAll(FEATURE_CODE_CONTEXT);
                wanted.add(config.omFeatureCodeColumn());
                wanted.add(config.brimFeatureCodeColumn());
            }
        }
        wanted.retainAll(available);
        return List.copyOf(wanted);
    }

    /**
     * The columns without which no rule can be evaluated. Checked once per request so a repointed
     * table fails with the real column list rather than silently reporting every row as clean.
     */
    public List<String> requiredColumns() {
        return List.of(
                config.banColumn(),
                config.statusColumn(),
                config.fcStatusColumn(),
                config.brimFcStateColumn(),
                config.omFeatureCodeColumn(),
                config.brimFeatureCodeColumn());
    }

    /** All three rules on one line, for logs and the health endpoint. */
    public String describe() {
        List<String> parts = new ArrayList<>(3);
        for (IssueType type : IssueType.values()) {
            parts.add(type.code() + ": " + ruleFor(type));
        }
        return String.join(" | ", parts);
    }

    /**
     * Null, empty and whitespace all collapse to {@code ""}; everything else is trimmed and
     * upper-cased. This is what makes {@code Active} and {@code ACTIVE} the same state.
     */
    static String canon(Object value) {
        return value == null ? "" : String.valueOf(value).trim().toUpperCase(Locale.ROOT);
    }
}
