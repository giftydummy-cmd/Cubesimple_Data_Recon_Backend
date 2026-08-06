package com.brightspeed.datarecon.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A single reconciliation row after classification.
 *
 * @param ban     the BAN exactly as stored in BigQuery
 * @param verdict the raw verdict value, rendered as text
 * @param healthy true when the verdict means "fully reconciled" and the row must be withheld
 * @param fields  every column of the source row, in schema order
 */
public record ReconRecord(String ban, String verdict, boolean healthy, Map<String, Object> fields) {

    public ReconRecord {
        // Not Map.copyOf: BigQuery rows legitimately contain NULLs, which Map.copyOf rejects.
        // LinkedHashMap also preserves the schema ordering the UI renders columns in.
        fields = Collections.unmodifiableMap(new LinkedHashMap<>(fields));
    }
}
