package com.brightspeed.datarecon.repository;

import com.brightspeed.datarecon.config.AppConfig;
// import com.brightspeed.datarecon.config.AppConfig.BanMatchMode;
import com.brightspeed.datarecon.exception.DataAccessException;
import com.brightspeed.datarecon.model.QueryOutcome;
import com.brightspeed.datarecon.util.RowMapper;
import com.google.cloud.bigquery.BigQuery;
import com.google.cloud.bigquery.BigQueryError;
import com.google.cloud.bigquery.BigQueryException;
import com.google.cloud.bigquery.FieldValueList;
import com.google.cloud.bigquery.JobId;
import com.google.cloud.bigquery.QueryJobConfiguration;
import com.google.cloud.bigquery.QueryParameterValue;
import com.google.cloud.bigquery.StandardSQLTypeName;
import com.google.cloud.bigquery.TableResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * All BigQuery access lives here. Nothing above this layer knows about jobs, schemas or SQL.
 *
 * <p>The BAN list is always passed as a named ARRAY parameter and expanded with {@code UNNEST},
 * never string-concatenated, so a BAN containing a quote cannot alter the statement.
 */
@Repository
public class BigQueryRepository {

    private static final Logger log = LoggerFactory.getLogger(BigQueryRepository.class);

    private final BigQuery bigQuery;
    private final AppConfig config;

    public BigQueryRepository(BigQuery bigQuery, AppConfig config) {
        this.bigQuery = bigQuery;
        this.config = config;
    }

    /**
     * Fetches every row whose BAN column matches one of {@code bans}.
     *
     * @param bans already trimmed, de-duplicated and (when match mode is NORMALIZED) upper-cased
     */
    public QueryOutcome fetchByBans(List<String> bans) {
        String sql = buildSelectByBans();
        Map<String, QueryParameterValue> params = new LinkedHashMap<>();
        params.put("bans", QueryParameterValue.array(bans.toArray(String[]::new), StandardSQLTypeName.STRING));

        log.debug("Querying {} for {} BAN(s)", config.qualifiedTable(), bans.size());
        return execute(sql, params);
    }

    /**
     * Fetches account-status rows (OM vs C360 vs BRIM) for the requested BANs from the separate
     * account-status table. Same parameterisation and match-mode rules as {@link #fetchByBans}.
     */
    public QueryOutcome fetchAccountStatusByBans(List<String> bans) {
        String column = "`" + config.accountStatusBanColumn() + "`";
        String predicate = switch (config.banMatchMode()) {
            case EXACT -> "CAST(" + column + " AS STRING)";
            case NORMALIZED -> "UPPER(TRIM(CAST(" + column + " AS STRING)))";
        };
        String sql = """
                SELECT *
                FROM %s
                WHERE %s IN UNNEST(@bans)"""
                .formatted(config.qualifiedAccountStatusTable(), predicate);

        Map<String, QueryParameterValue> params = new LinkedHashMap<>();
        params.put("bans", QueryParameterValue.array(bans.toArray(String[]::new), StandardSQLTypeName.STRING));

        log.debug("Querying {} for {} BAN(s)", config.qualifiedAccountStatusTable(), bans.size());
        return execute(sql, params);
    }

    /** Cheap round-trip used at boot to prove credentials, project and region all work. */
    public void verifyConnectivity() {
        String sql = "SELECT COUNT(*) AS row_count FROM " + config.qualifiedTable();
        QueryOutcome outcome = execute(sql, Map.of());
        Object count = outcome.rows().isEmpty() ? "?" : outcome.rows().get(0).get("row_count");
        log.info("Connectivity check passed: {} holds {} row(s)", config.qualifiedTable(), count);
    }

    /**
     * Builds the reconciliation SELECT.
     *
     * <p>Identifiers come from configuration that was whitelisted against
     * {@code [A-Za-z_][A-Za-z0-9_]*} at startup, so back-tick quoting here is safe.
     */
    String buildSelectByBans() {
        String column = "`" + config.banColumn() + "`";
        String predicate = switch (config.banMatchMode()) {
            // Compared as stored: keeps partition and cluster pruning intact on large tables.
            case EXACT -> "STRING".equals(config.banColumnType())
                    ? column
                    : "CAST(" + column + " AS STRING)";
            // Survives case and whitespace drift between the pasted list and the warehouse.
            case NORMALIZED -> "UPPER(TRIM(CAST(" + column + " AS STRING)))";
        };

        return """
                SELECT *
                FROM %s
                WHERE %s IN UNNEST(@bans)"""
                .formatted(config.qualifiedTable(), predicate);
    }

    private QueryOutcome execute(String sql, Map<String, QueryParameterValue> namedParameters) {
        long started = System.nanoTime();

        QueryJobConfiguration.Builder builder = QueryJobConfiguration.newBuilder(sql)
                .setUseLegacySql(false)
                .setJobTimeoutMs(config.queryTimeoutMs());
        namedParameters.forEach(builder::addNamedParameter);

        JobId jobId = JobId.newBuilder()
                .setJob("data-recon-" + UUID.randomUUID())
                .setLocation(config.location())
                .build();

        try {
            TableResult result = bigQuery.query(builder.build(), jobId);

            List<String> columns = RowMapper.columnNames(result.getSchema().getFields());
            List<Map<String, Object>> rows = new ArrayList<>();
            boolean truncated = false;

            for (FieldValueList row : result.iterateAll()) {
                if (rows.size() >= config.maxRows()) {
                    truncated = true;
                    break;
                }
                rows.add(RowMapper.toMap(result.getSchema().getFields(), row));
            }

            long elapsedMs = (System.nanoTime() - started) / 1_000_000L;
            if (truncated) {
                log.warn("Result truncated at query.maxRows={} for job {}; raise the limit to see the rest",
                        config.maxRows(), jobId.getJob());
            }
            log.info("BigQuery job {} returned {} row(s) in {} ms", jobId.getJob(), rows.size(), elapsedMs);

            return new QueryOutcome(columns, rows, sql, jobId.getJob(), elapsedMs, truncated);

        } catch (BigQueryException e) {
            throw new DataAccessException(describe(e), e);
        } catch (InterruptedException e) {
            // Restore the flag so an outer shutdown can still observe the interruption.
            Thread.currentThread().interrupt();
            throw new DataAccessException("The BigQuery query was interrupted before it completed.", e);
        } catch (RuntimeException e) {
            throw new DataAccessException("Unexpected failure while querying BigQuery: " + e.getMessage(), e);
        }
    }

    /** Turns BigQuery's error codes into something an operator can act on. */
    private String describe(BigQueryException e) {
        BigQueryError error = e.getError();
        String reason = error == null ? null : error.getReason();
        String message = error == null ? e.getMessage() : error.getMessage();

        String hint = switch (reason == null ? "" : reason) {
            case "notFound" -> " Check bigquery.projectId / dataset / table, and that bigquery.location ('"
                    + config.location() + "') matches the dataset's region.";
            case "accessDenied" -> " The service account needs roles/bigquery.dataViewer on the dataset "
                    + "and roles/bigquery.jobUser on the project.";
            case "invalidQuery" -> " Check bigquery.banColumn ('" + config.banColumn()
                    + "') — it must exist in " + config.qualifiedTable() + ".";
            case "rateLimitExceeded", "quotaExceeded" -> " BigQuery is rate-limiting this project; retry shortly.";
            default -> "";
        };

        return "BigQuery rejected the query" + (reason == null ? "" : " (" + reason + ")") + ": " + message + hint;
    }

    /** Exposed for the health endpoint. */
    public String targetTable() {
        return config.projectId() + "." + config.dataset() + "." + config.table();
    }
}
