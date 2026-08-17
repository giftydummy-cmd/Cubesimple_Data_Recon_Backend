package com.brightspeed.datarecon.tools;

import com.brightspeed.datarecon.config.AppConfig;
import com.brightspeed.datarecon.config.BigQueryClientFactory;
import com.google.cloud.bigquery.BigQuery;
import com.google.cloud.bigquery.CsvOptions;
import com.google.cloud.bigquery.Field;
import com.google.cloud.bigquery.Job;
import com.google.cloud.bigquery.JobId;
import com.google.cloud.bigquery.JobInfo;
import com.google.cloud.bigquery.Schema;
import com.google.cloud.bigquery.StandardSQLTypeName;
import com.google.cloud.bigquery.StandardTableDefinition;
import com.google.cloud.bigquery.Table;
import com.google.cloud.bigquery.TableDataWriteChannel;
import com.google.cloud.bigquery.TableId;
import com.google.cloud.bigquery.WriteChannelConfiguration;

import java.io.BufferedReader;
import java.nio.channels.Channels;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * One-off operational tool: uploads any local CSV into a BigQuery table in the configured dataset.
 * Not a Spring bean — run it directly when a table needs (re)loading:
 *
 * <pre>
 *   mvn -q compile org.codehaus.mojo:exec-maven-plugin:3.5.0:java \
 *       -Dexec.mainClass=com.brightspeed.datarecon.tools.CsvTableLoader \
 *       -Dexec.args="&lt;tableName&gt; &lt;csvFile&gt;"
 * </pre>
 *
 * <p>The schema is derived from the CSV header: one STRING column per field, with spaced header
 * names rewritten to underscore identifiers. Every column is STRING on purpose — autodetect turns
 * id columns such as {@code BRIM Contract ID} into INTEGER, which strips their leading zeros.
 * The table is replaced wholesale (WRITE_TRUNCATE), so re-running is safe.
 */
public final class CsvTableLoader {

    private CsvTableLoader() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("Usage: CsvTableLoader <tableName> <csvFile>");
            System.exit(1);
        }
        String tableName = args[0];
        Path csv = Path.of(args[1]);
        if (!Files.isRegularFile(csv)) {
            System.err.println("CSV file not found: " + csv.toAbsolutePath());
            System.exit(1);
        }

        Schema schema = schemaFromHeader(readHeader(csv));

        AppConfig config = AppConfig.load();
        BigQuery bigQuery = new BigQueryClientFactory().bigQuery(config);
        TableId tableId = TableId.of(config.projectId(), config.dataset(), tableName);

        WriteChannelConfiguration writeConfig = WriteChannelConfiguration.newBuilder(tableId)
                .setFormatOptions(CsvOptions.newBuilder().setSkipLeadingRows(1).build())
                .setSchema(schema)
                .setWriteDisposition(JobInfo.WriteDisposition.WRITE_TRUNCATE)
                .build();
        JobId jobId = JobId.newBuilder()
                .setJob("data-recon-load-" + UUID.randomUUID())
                .setLocation(config.location())
                .build();

        System.out.printf("Loading %s into %s.%s.%s (%d columns) ...%n",
                csv.toAbsolutePath(), config.projectId(), config.dataset(), tableName,
                schema.getFields().size());

        TableDataWriteChannel writer = bigQuery.writer(jobId, writeConfig);
        try (var out = Channels.newOutputStream(writer)) {
            Files.copy(csv, out);
        }
        // The job handle only exists once the channel is closed and the upload is finalised.
        Job job = writer.getJob().waitFor();

        if (job.getStatus().getError() != null) {
            System.err.println("Load FAILED: " + job.getStatus().getError());
            System.exit(1);
        }

        Table table = bigQuery.getTable(tableId);
        System.out.println("Load OK. Rows: " + table.getNumRows());
        System.out.println("Schema:");
        for (Field field : ((StandardTableDefinition) table.getDefinition()).getSchema().getFields()) {
            System.out.printf("  %-30s %s%n", field.getName(), field.getType());
        }
    }

    private static String readHeader(Path csv) throws Exception {
        try (BufferedReader reader = Files.newBufferedReader(csv, StandardCharsets.UTF_8)) {
            String header = reader.readLine();
            if (header == null || header.isBlank()) {
                throw new IllegalArgumentException("CSV has no header row: " + csv.toAbsolutePath());
            }
            // Strip a UTF-8 BOM so the first column does not become "_BAN".
            return header.startsWith("﻿") ? header.substring(1) : header;
        }
    }

    static Schema schemaFromHeader(String header) {
        Set<String> used = new LinkedHashSet<>();
        List<Field> fields = new ArrayList<>();
        for (String raw : splitCsvLine(header)) {
            String name = toColumnName(raw);
            // BigQuery rejects duplicate column names; "Status" twice becomes "Status" and "Status_2".
            String unique = name;
            for (int n = 2; !used.add(unique); n++) {
                unique = name + "_" + n;
            }
            fields.add(Field.of(unique, StandardSQLTypeName.STRING));
        }
        return Schema.of(fields);
    }

    /** Minimal RFC-4180 split: enough for a header row, including quoted fields with commas. */
    static List<String> splitCsvLine(String line) {
        List<String> out = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quoted) {
                if (c == '"') {
                    if (i + 1 < line.length() && line.charAt(i + 1) == '"') {
                        cell.append('"');
                        i++;
                    } else {
                        quoted = false;
                    }
                } else {
                    cell.append(c);
                }
            } else if (c == '"') {
                quoted = true;
            } else if (c == ',') {
                out.add(cell.toString());
                cell.setLength(0);
            } else {
                cell.append(c);
            }
        }
        out.add(cell.toString());
        return out;
    }

    /** {@code "C360 SiteID"} -> {@code C360_SiteID}; anything not [A-Za-z0-9_] becomes an underscore. */
    static String toColumnName(String rawHeader) {
        String trimmed = rawHeader.trim();
        if (trimmed.isEmpty()) {
            return "column";
        }
        StringBuilder sb = new StringBuilder(trimmed.length());
        for (char c : trimmed.toCharArray()) {
            boolean ok = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_';
            char next = ok ? c : '_';
            // Collapse runs of separators, e.g. "Rate ($)" -> "Rate_".
            if (next == '_' && sb.length() > 0 && sb.charAt(sb.length() - 1) == '_') {
                continue;
            }
            sb.append(next);
        }
        // A column may not start with a digit.
        if (sb.length() == 0 || Character.isDigit(sb.charAt(0))) {
            sb.insert(0, '_');
        }
        return sb.toString();
    }
}
