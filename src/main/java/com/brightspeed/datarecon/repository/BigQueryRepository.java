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
import com.google.cloud.bigquery.Job;
import com.google.cloud.bigquery.JobId;
import com.google.cloud.bigquery.JobInfo;
import com.google.cloud.bigquery.JobStatistics;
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
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * All BigQuery access lives here. Nothing above this layer knows about jobs, schemas or SQL.
 *
 * <p>Both checks run the reconciliation logic live against the OM / BRIM / C360 source tables in
 * the warehouse. Nothing is read from a pre-materialised {@code recon.*} table any more; the two
 * queries in {@code src/main/resources/sql/} produce the same column names, in the same order, that
 * those tables held, so the layers above are unchanged.
 *
 * <p>The BAN list is always passed as a named ARRAY parameter and expanded with {@code UNNEST},
 * never string-concatenated, so a BAN containing a quote cannot alter the statement.
 */
@Repository
public class BigQueryRepository {

    private static final Logger log = LoggerFactory.getLogger(BigQueryRepository.class);

    static final String RECON_SQL = "/sql/product_feature_recon.sql";
    static final String ACCOUNT_STATUS_SQL = "/sql/account_status_recon.sql";

    /**
     * Every source table the two queries read, for the "you need access to these" message. Access
     * is granted per dataset in practice, but an operator opening a ticket needs the table list.
     */
    private static final List<String> SOURCE_TABLES = List.of(
            "da-prod-dwh-dw01.DP_BASE_SNOW_V.CUSTOMER_ACCOUNT_V",
            "da-prod-dwh-dw01.DP_BASE_SNOW_V.CMN_LOCATION_V",
            "da-prod-dwh-dw01.DP_BASE_SNOW_V.SN_PRD_INVT_PRODUCT_INVENTORY_V",
            "da-prod-dwh-dw01.DP_BASE_SNOW_V.SN_PRD_INVT_PRODUCT_CHARACTERISTICS_V",
            "da-prod-dwh-dw01.DP_BASE_SNOW_V.SN_PRD_PM_PRODUCT_OFFERING_V",
            "da-prod-dwh-dw01.DP_BASE_SNOW_V.SN_PRD_PM_CHARACTERISTIC_V",
            "da-prod-dwh-dw01.DP_BASE_SNOW_CM_V.CMN_LOCATION_V",
            "da-prod-dwh-dw01.DP_BASE_C360_V.CUSTOMER360_V",
            "da-prod-rpt-finance.AV_BRSPD_DS_RAR.BRIM_PROD_SUBSCRIPTIONS",
            "da-prod-rpt-finance.AV_BRSPD_DS_RAR.BUSINESS_SEGMENT_V",
            "da-prod-rpt-finance.BRSPD_DS_RAR.DFKK_VT_I",
            "da-prod-rpt-finance.BRSPD_DS_RAR.DFKKINVDOC_I");

    private final BigQuery bigQuery;
    private final AppConfig config;

    /** Both queries are read and bound once: a broken file must fail at boot, not on first click. */
    private final String reconSql;
    private final String accountStatusSql;

    public BigQueryRepository(BigQuery bigQuery, AppConfig config) {
        this.bigQuery = bigQuery;
        this.config = config;
        this.reconSql = SqlTemplate.load(RECON_SQL, config.banMatchMode());
        this.accountStatusSql = SqlTemplate.load(ACCOUNT_STATUS_SQL, config.banMatchMode());
    }

    /**
     * Runs the product / feature reconciliation for {@code bans}: OM (ServiceNow C360) against
     * BRIM, one row per feature code, carrying the {@code Verdict} the service classifies on.
     *
     * @param bans already trimmed, de-duplicated and (when match mode is NORMALIZED) upper-cased
     */
    public QueryOutcome fetchByBans(List<String> bans) {
        log.debug("Running {} for {} BAN(s)", RECON_SQL, bans.size());
        return execute(reconSql, banParameters(bans));
    }

    /**
     * Runs the account-status reconciliation (OM vs C360 vs BRIM) for the requested BANs. Same
     * parameterisation and match-mode rules as {@link #fetchByBans}.
     */
    public QueryOutcome fetchAccountStatusByBans(List<String> bans) {
        log.debug("Running {} for {} BAN(s)", ACCOUNT_STATUS_SQL, bans.size());
        return execute(accountStatusSql, banParameters(bans));
    }

    private static Map<String, QueryParameterValue> banParameters(List<String> bans) {
        Map<String, QueryParameterValue> params = new LinkedHashMap<>();
        params.put("bans", QueryParameterValue.array(bans.toArray(String[]::new), StandardSQLTypeName.STRING));
        return params;
    }

    /**
     * Boot-time probe. Both queries are dry-run, which validates the SQL and checks the caller can
     * actually read every source table without scanning a byte — so a missing grant is reported at
     * startup and on {@code /health}, rather than on an operator's first search.
     */
    public void verifyConnectivity() {
        dryRun(RECON_SQL, reconSql);
        dryRun(ACCOUNT_STATUS_SQL, accountStatusSql);
    }

    private void dryRun(String name, String sql) {
        QueryJobConfiguration configuration = QueryJobConfiguration.newBuilder(sql)
                .setUseLegacySql(false)
                .setDryRun(true)
                .setUseQueryCache(false)
                .addNamedParameter("bans",
                        QueryParameterValue.array(new String[] {"0"}, StandardSQLTypeName.STRING))
                .build();
        try {
            Job job = bigQuery.create(JobInfo.of(configuration));
            JobStatistics.QueryStatistics stats = job.getStatistics();
            log.info("Connectivity check passed for {} (~{} MB would be scanned per run)",
                    name, stats.getTotalBytesProcessed() == null ? "?" : stats.getTotalBytesProcessed() / 1_048_576L);
        } catch (BigQueryException e) {
            throw new DataAccessException(describe(e), e);
        }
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

        // "You are not allowed to read the warehouse" is the one failure an end user, not just an
        // operator, has to understand — the console shows this sentence verbatim. It leads.
        if ("accessDenied".equals(reason) || looksLikeAccessDenied(message)) {
            return "Need access to the BigQuery. " + needAccessDetail() + " BigQuery said: " + message;
        }

        String hint = switch (reason == null ? "" : reason) {
            case "notFound" -> " A source table was not found — that is also what BigQuery returns when the "
                    + "caller may not see it. " + needAccessDetail()
                    + " Also check that bigquery.location ('" + config.location()
                    + "') matches the source datasets' region.";
            case "invalidQuery" -> " The reconciliation SQL was rejected. Check "
                    + "src/main/resources" + RECON_SQL + " and src/main/resources" + ACCOUNT_STATUS_SQL
                    + " against the current warehouse schema.";
            case "rateLimitExceeded", "quotaExceeded" -> " BigQuery is rate-limiting this project; retry shortly.";
            default -> "";
        };

        return "BigQuery rejected the query" + (reason == null ? "" : " (" + reason + ")") + ": " + message + hint;
    }

    /**
     * A denied grant does not always arrive as a structured {@code accessDenied} reason — a dry run
     * of a query over an unreadable table reports it in the message instead.
     */
    private static boolean looksLikeAccessDenied(String message) {
        if (message == null) {
            return false;
        }
        String lower = message.toLowerCase(Locale.ROOT);
        return lower.contains("access denied") || lower.contains("permission denied")
                || lower.contains("permission bigquery.");
    }

    private String needAccessDetail() {
        return "The service account used by this backend cannot read the OM / BRIM / C360 source "
                + "tables that the reconciliation queries. Grant it roles/bigquery.dataViewer on "
                + "da-prod-dwh-dw01 (DP_BASE_SNOW_V, DP_BASE_SNOW_CM_V, DP_BASE_C360_V) and "
                + "da-prod-rpt-finance (AV_BRSPD_DS_RAR, BRSPD_DS_RAR), plus roles/bigquery.jobUser "
                + "on " + config.projectId() + ".";
    }

    /** Every source table the reconciliation reads. Exposed for the health endpoint and diagnostics. */
    public static List<String> sourceTables() {
        return SOURCE_TABLES;
    }

    /** What the rows came from, for messages that used to name the table. */
    public String source() {
        return "the reconciliation query (src/main/resources" + RECON_SQL + ")";
    }
}
