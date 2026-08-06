package com.brightspeed.datarecon.util;

import com.google.cloud.bigquery.Field;
import com.google.cloud.bigquery.FieldList;
import com.google.cloud.bigquery.FieldValue;
import com.google.cloud.bigquery.FieldValueList;
import com.google.cloud.bigquery.StandardSQLTypeName;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Converts a BigQuery {@link FieldValueList} into a plain, JSON-serialisable map.
 *
 * <p>The mapper is schema-agnostic on purpose: whatever columns the query returns become keys, in
 * the order BigQuery reports them, so the UI can render an unknown table without a code change.
 */
public final class RowMapper {

    private static final Logger log = LoggerFactory.getLogger(RowMapper.class);

    private RowMapper() {
    }

    /** Column names in schema order. */
    public static List<String> columnNames(FieldList schemaFields) {
        List<String> names = new ArrayList<>(schemaFields.size());
        for (Field field : schemaFields) {
            names.add(field.getName());
        }
        return List.copyOf(names);
    }

    /** Maps one result row. Keys are column names; values are String/Number/Boolean/List/Map/null. */
    public static Map<String, Object> toMap(FieldList schemaFields, FieldValueList row) {
        Map<String, Object> out = new LinkedHashMap<>(Math.max(8, schemaFields.size() * 2));
        for (int i = 0; i < schemaFields.size(); i++) {
            Field field = schemaFields.get(i);
            out.put(field.getName(), convert(field, row.get(i)));
        }
        return out;
    }

    private static Object convert(Field field, FieldValue value) {
        if (value == null || value.isNull()) {
            return null;
        }

        // REPEATED columns arrive as a list of values, each shaped like the field's own type.
        if (field.getMode() == Field.Mode.REPEATED && value.getAttribute() == FieldValue.Attribute.REPEATED) {
            List<Object> items = new ArrayList<>();
            for (FieldValue element : value.getRepeatedValue()) {
                items.add(convertScalarOrRecord(field, element));
            }
            return items;
        }

        return convertScalarOrRecord(field, value);
    }

    private static Object convertScalarOrRecord(Field field, FieldValue value) {
        if (value == null || value.isNull()) {
            return null;
        }
        if (value.getAttribute() == FieldValue.Attribute.RECORD) {
            FieldList subFields = field.getSubFields();
            if (subFields == null) {
                return value.getValue();
            }
            return toMap(subFields, value.getRecordValue());
        }
        return convertScalar(field, value);
    }

    private static Object convertScalar(Field field, FieldValue value) {
        StandardSQLTypeName type;
        try {
            type = field.getType().getStandardType();
        } catch (RuntimeException e) {
            log.debug("Unknown type for column '{}', falling back to string", field.getName());
            return value.getStringValue();
        }

        try {
            return switch (type) {
                case BOOL -> value.getBooleanValue();
                case INT64 -> value.getLongValue();
                case FLOAT64 -> value.getDoubleValue();
                // Emitted as strings: JavaScript numbers cannot hold NUMERIC/BIGNUMERIC precision.
                case NUMERIC, BIGNUMERIC -> value.getNumericValue().toPlainString();
                case BYTES -> Base64.getEncoder().encodeToString(value.getBytesValue());
                case TIMESTAMP -> Instant.ofEpochMilli(value.getTimestampValue() / 1000L).toString();
                // DATE / DATETIME / TIME / GEOGRAPHY / JSON / INTERVAL are already canonical strings.
                default -> value.getStringValue();
            };
        } catch (RuntimeException e) {
            log.warn("Could not convert column '{}' of type {}; returning its raw string form",
                    field.getName(), type, e);
            return value.getStringValue();
        }
    }
}
