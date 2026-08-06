package com.brightspeed.datarecon.util;

import com.brightspeed.datarecon.config.AppConfig;
import com.brightspeed.datarecon.config.AppConfig.VerdictFormat;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Decides whether a row's Verdict means "healthy" (and must therefore be hidden from the UI) or
 * "discrepancy" (and must be returned).
 *
 * <p>The comparison is deliberately conservative: when a value cannot be interpreted, the row is
 * treated as a <em>discrepancy</em>. Showing an extra row is a nuisance; silently hiding a broken
 * account is a defect.
 */
public final class VerdictEvaluator {

    private static final Logger log = LoggerFactory.getLogger(VerdictEvaluator.class);

    /** Percentages are compared with a tolerance so 100.0000001 from a FLOAT64 still counts. */
    private static final double EPSILON = 1e-9;

    private final String healthyLiteral;
    private final VerdictFormat format;
    private final boolean nullIsHealthy;

    /** Guards a one-shot hint written when AUTO mode probably should have been FRACTION. */
    private final AtomicBoolean fractionHintLogged = new AtomicBoolean(false);

    public VerdictEvaluator(AppConfig config) {
        this.healthyLiteral = config.healthyVerdict().trim();
        this.format = config.verdictFormat();
        this.nullIsHealthy = config.nullVerdictIsHealthy();
    }

    /**
     * @return {@code true} when the verdict indicates a fully reconciled account, i.e. the row must
     *         NOT be sent to the frontend.
     */
    public boolean isHealthy(Object rawVerdict) {
        if (rawVerdict == null) {
            return nullIsHealthy;
        }
        String text = String.valueOf(rawVerdict).trim();
        if (text.isEmpty()) {
            return nullIsHealthy;
        }

        return switch (format) {
            case LITERAL -> text.equalsIgnoreCase(healthyLiteral);
            // For columns holding a sentence: "100% Account, product, feature matches".
            case PREFIX -> !healthyLiteral.isEmpty()
                    && text.regionMatches(true, 0, healthyLiteral, 0, healthyLiteral.length());
            case PERCENT -> matchesNumber(text, 100d);
            case FRACTION -> matchesNumber(text, 1d);
            case AUTO -> autoMatch(text);
        };
    }

    private boolean autoMatch(String text) {
        if (text.equalsIgnoreCase(healthyLiteral)) {
            return true;
        }
        Double numeric = parseNumber(text);
        if (numeric == null) {
            return false;
        }
        if (Math.abs(numeric - 100d) < EPSILON) {
            return true;
        }
        // A column that only ever holds 0..1 is a ratio, not a percentage. We do NOT guess here,
        // because treating 1.0 as healthy would also make a genuine "1%" row disappear.
        if (Math.abs(numeric - 1d) < EPSILON && fractionHintLogged.compareAndSet(false, true)) {
            log.warn("Verdict value '{}' looks like a ratio rather than a percentage. "
                            + "If your column stores 1.0 for a perfect match, set "
                            + "bigquery.verdictFormat=FRACTION in application.properties.", text);
        }
        return false;
    }

    private boolean matchesNumber(String text, double healthyValue) {
        Double numeric = parseNumber(text);
        return numeric != null && Math.abs(numeric - healthyValue) < EPSILON;
    }

    /** Accepts "100", "100%", "100 %", "99.5%", "1,00" is rejected. Returns null when unparseable. */
    private static Double parseNumber(String text) {
        String cleaned = text.trim();
        if (cleaned.endsWith("%")) {
            cleaned = cleaned.substring(0, cleaned.length() - 1).trim();
        }
        cleaned = cleaned.replace(",", "").replace("_", "");
        if (cleaned.isEmpty()) {
            return null;
        }
        try {
            return new BigDecimal(cleaned).doubleValue();
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Extracts the verdict as a percentage for display/sorting, or {@code null} when the value is
     * not numeric at all.
     */
    public static Double asPercent(Object rawVerdict, VerdictFormat format) {
        if (rawVerdict == null) {
            return null;
        }
        Double numeric = parseNumber(String.valueOf(rawVerdict));
        if (numeric == null) {
            return null;
        }
        return format == VerdictFormat.FRACTION ? numeric * 100d : numeric;
    }

    /** Human-readable description of the current rule, used in logs and the health endpoint. */
    public String describe() {
        return "format=%s healthy='%s' nullIsHealthy=%s"
                .formatted(format.name().toLowerCase(Locale.ROOT), healthyLiteral, nullIsHealthy);
    }
}
