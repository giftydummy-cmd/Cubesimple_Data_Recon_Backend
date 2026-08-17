package com.brightspeed.datarecon.model;

/**
 * The three discrepancies {@code /check-bans} looks for, all of them derived from a single row of
 * {@code bigquery.table}. The rules themselves live in
 * {@link com.brightspeed.datarecon.util.IssueEvaluator}; this enum carries only what the console
 * needs in order to render the finding.
 *
 * <p>One row can raise more than one of these — in the current data a row whose product could not
 * be matched almost always has an empty BRIM feature code as well, so it raises both
 * {@link #PRODUCT_ID_MISMATCH} and {@link #FEATURE_CODE_MISMATCH}. Each issue is reported in its
 * own group, so such a row legitimately appears twice.
 */
public enum IssueType {

    /**
     * The product itself could not be tied together across the two systems, which is why the
     * feature-level columns on the same row are usually empty too. Highest severity: nothing
     * downstream of it can be trusted.
     */
    PRODUCT_ID_MISMATCH(
            "Product ID mismatch",
            "The product could not be matched between OM and BRIM.",
            Severity.HIGH),

    /**
     * The feature exists on both sides but they disagree on whether it is active. Medium: billing
     * and provisioning are describing the same feature, just in different states.
     */
    FEATURE_CODE_STATE_MISMATCH(
            "Feature code state mismatch",
            "OM and BRIM disagree on the feature's state.",
            Severity.MEDIUM),

    /**
     * The feature codes themselves differ, so the two systems are not describing the same feature
     * at all. High, for the same reason as a product mismatch.
     */
    FEATURE_CODE_MISMATCH(
            "Feature code mismatch",
            "The feature code differs between OM and BRIM.",
            Severity.HIGH);

    /** Matches the console's {@code sev-High} / {@code sev-Medium} styling. */
    public static final class Severity {
        public static final String HIGH = "High";
        public static final String MEDIUM = "Medium";

        private Severity() {
        }
    }

    private final String title;
    private final String summary;
    private final String severity;

    IssueType(String title, String summary, String severity) {
        this.title = title;
        this.summary = summary;
        this.severity = severity;
    }

    /** Stable machine-readable identifier; the enum name doubles as the issue code. */
    public String code() {
        return name();
    }

    /** Heading shown on the issue card, e.g. "Feature code mismatch". */
    public String title() {
        return title;
    }

    /** One sentence explaining what the finding means, independent of column names. */
    public String summary() {
        return summary;
    }

    public String severity() {
        return severity;
    }
}
