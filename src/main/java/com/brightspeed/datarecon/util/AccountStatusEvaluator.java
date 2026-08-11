package com.brightspeed.datarecon.util;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Decides whether the three systems (OM, C360, BRIM) agree on an account's status.
 *
 * <p>Each system spells the same state differently — OM says {@code inactive}, C360 says
 * {@code Inactive}, BRIM says {@code Z003-INACVOLNDISCNCT} — so raw string comparison is useless.
 * Every raw value is first normalised into a canonical bucket, and the account is a mismatch when
 * the three buckets are not all identical.
 *
 * <p>Deliberately conservative, like {@link VerdictEvaluator}: a value we cannot interpret becomes
 * {@code UNKNOWN}, which never equals a known bucket, so an unrecognised status shows up as a
 * mismatch instead of being silently hidden.
 */
public final class AccountStatusEvaluator {

    /** Raw status (upper-cased, whitespace-collapsed, underscores as spaces) to canonical bucket. */
    private static final Map<String, String> BUCKETS = Map.ofEntries(
            // active
            Map.entry("ACTIVE", "ACTIVE"),
            Map.entry("RESTORE ALL", "ACTIVE"),
            // inactive / disconnected
            Map.entry("INACTIVE", "INACTIVE"),
            Map.entry("Z003-INACVOLNDISCNCT", "INACTIVE"),
            Map.entry("DISCONNECT ALL", "INACTIVE"),
            Map.entry("DISCONNECT NON ES", "INACTIVE"),
            Map.entry("DISCONNECCT NON ES", "INACTIVE"),   // typo as it appears in the data
            Map.entry("NPDC-NOPAYPOSTPAIDDC", "INACTIVE"),
            // payment trouble
            Map.entry("JEOPARDY", "JEOPARDY"),
            Map.entry("PAYMENT PAST DUE", "JEOPARDY"),
            // lifecycle
            Map.entry("PENDING", "PENDING"),
            Map.entry("PENDING DISCONNECT", "PENDING_DISCONNECT"),
            Map.entry("PAUSED", "PAUSED"),
            Map.entry("CANCELLED", "CANCELLED"),
            // suspended
            Map.entry("SUSPENDED", "SUSPENDED"),
            Map.entry("SUSPEND ALL", "SUSPENDED"),
            Map.entry("SUSPEND NON ES", "SUSPENDED"),
            Map.entry("SUSPEND ALL DISCONNECT NON ES", "SUSPENDED"),
            Map.entry("RESTORE ES SUSPEND NON ES", "SUSPENDED"),
            // the account is not known to that system at all
            Map.entry("NOT IN C360", "NOT_PRESENT"),
            Map.entry("NOT IN BRIM", "NOT_PRESENT"),
            Map.entry("NOT IN OM", "NOT_PRESENT"));

    private AccountStatusEvaluator() {
    }

    /** Canonical bucket for a raw status value; {@code UNKNOWN} when null, blank or unrecognised. */
    public static String normalize(Object rawStatus) {
        if (rawStatus == null) {
            return "UNKNOWN";
        }
        String cleaned = String.valueOf(rawStatus)
                .trim()
                .toUpperCase(Locale.ROOT)
                .replace('_', ' ')
                .replaceAll("\\s+", " ");
        if (cleaned.isEmpty()) {
            return "UNKNOWN";
        }
        return BUCKETS.getOrDefault(cleaned, "UNKNOWN");
    }

    /**
     * The narrower two-system rule the ServiceNow {@code om_c360_sync} flow acts on: OM is treated
     * as the source of truth and C360 is brought into line with it, so BRIM is deliberately not
     * consulted here. An account can therefore be a three-way mismatch (reported by
     * {@link #isMismatch}) while OM and C360 already agree — that one is not this flow's to fix.
     *
     * @return true when OM and C360 resolve to different canonical buckets.
     */
    public static boolean isOmC360Mismatch(Object omStatus, Object c360Status) {
        return !normalize(omStatus).equals(normalize(c360Status));
    }

    /** @return true when OM, C360 and BRIM do not all resolve to the same canonical bucket. */
    public static boolean isMismatch(Object omStatus, Object c360Status, Object brimStatus) {
        Set<String> buckets = new LinkedHashSet<>();
        buckets.add(normalize(omStatus));
        buckets.add(normalize(c360Status));
        buckets.add(normalize(brimStatus));
        return buckets.size() > 1;
    }
}
