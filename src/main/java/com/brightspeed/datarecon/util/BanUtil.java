package com.brightspeed.datarecon.util;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/** Normalisation helpers shared by the service and the repository. */
public final class BanUtil {

    private BanUtil() {
    }

    /** Trims, drops blanks, and de-duplicates while preserving the caller's ordering. */
    public static List<String> clean(List<String> raw) {
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        if (raw != null) {
            for (String value : raw) {
                if (value == null) {
                    continue;
                }
                String trimmed = value.trim();
                if (!trimmed.isEmpty()) {
                    seen.add(trimmed);
                }
            }
        }
        return List.copyOf(seen);
    }

    /** The form used when {@code bigquery.banMatchMode=NORMALIZED}. */
    public static String normalize(String ban) {
        return ban == null ? "" : ban.trim().toUpperCase(Locale.ROOT);
    }

    /** Normalises every element, de-duplicating collisions that only differed by case. */
    public static List<String> normalizeAll(List<String> bans) {
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        for (String ban : bans) {
            String n = normalize(ban);
            if (!n.isEmpty()) {
                seen.add(n);
            }
        }
        return List.copyOf(seen);
    }
}
