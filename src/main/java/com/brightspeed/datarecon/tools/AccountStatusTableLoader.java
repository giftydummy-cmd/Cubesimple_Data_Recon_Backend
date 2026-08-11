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

import java.nio.channels.Channels;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

/**
 * One-off operational tool: uploads a local CSV into a BigQuery table in the configured dataset.
 * Not a Spring bean — run it directly when a table needs (re)loading:
 *
 * <pre>
 *   mvn -q compile org.codehaus.mojo:exec-maven-plugin:3.5.0:java \
 *       -Dexec.mainClass=com.brightspeed.datarecon.tools.AccountStatusTableLoader \
 *       -Dexec.args="&lt;tableName&gt; &lt;csvFile&gt;"
 * </pre>
 *
 * The schema is declared explicitly (all STRING, underscore names) rather than autodetected:
 * autodetect keeps the CSV's spaced header names and turns id columns into INTEGER, which strips
 * their leading zeros. The table is replaced wholesale (WRITE_TRUNCATE), so re-running is safe.
 */
public final class AccountStatusTableLoader {

    private AccountStatusTableLoader() {
    }

    public static void main(String[] args) throws Exception {
        String tableName = args.length > 0 ? args[0] : "account_status";
        Path csv = Path.of(args.length > 1 ? args[1] : "bquxjob_680ea106_19fecb0b10c.csv");
        if (!Files.isRegularFile(csv)) {
            System.err.println("CSV file not found: " + csv.toAbsolutePath());
            System.exit(1);
        }

        AppConfig config = AppConfig.load();
        BigQuery bigQuery = new BigQueryClientFactory().bigQuery(config);
        TableId tableId = TableId.of(config.projectId(), config.dataset(), tableName);

        Schema schema = Schema.of(
                Field.of("Billing_Account_Number", StandardSQLTypeName.STRING),
                Field.of("Account_Type", StandardSQLTypeName.STRING),
                Field.of("OM_AMS_ID", StandardSQLTypeName.STRING),
                Field.of("C360_Address_ID", StandardSQLTypeName.STRING),
                Field.of("OM_Account_Status", StandardSQLTypeName.STRING),
                Field.of("C360_Account_Status", StandardSQLTypeName.STRING),
                Field.of("BRIM_Account_Status", StandardSQLTypeName.STRING));

        WriteChannelConfiguration writeConfig = WriteChannelConfiguration.newBuilder(tableId)
                .setFormatOptions(CsvOptions.newBuilder().setSkipLeadingRows(1).build())
                .setSchema(schema)
                .setWriteDisposition(JobInfo.WriteDisposition.WRITE_TRUNCATE)
                .build();
        JobId jobId = JobId.newBuilder()
                .setJob("data-recon-load-" + UUID.randomUUID())
                .setLocation(config.location())
                .build();

        System.out.printf("Loading %s into %s.%s.%s ...%n",
                csv.toAbsolutePath(), config.projectId(), config.dataset(), tableName);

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
}
