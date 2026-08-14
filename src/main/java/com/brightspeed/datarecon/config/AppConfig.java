package com.brightspeed.datarecon.config;

import com.brightspeed.datarecon.exception.ConfigurationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.regex.Pattern;

/**
 * Immutable application configuration.
 *
 * <p>Values are resolved with the following precedence (first hit wins):
 * <ol>
 *   <li>JVM system property   — {@code -Dbigquery.projectId=...}</li>
 *   <li>Environment variable  — {@code BIGQUERY_PROJECT_ID} (key upper-cased, dots/dashes to underscores)</li>
 *   <li>External file         — {@code ./application.properties} beside the working directory</li>
 *   <li>Classpath file        — {@code /application.properties} baked into the jar (defaults)</li>
 * </ol>
 * That ordering means the shipped jar never has to be rebuilt to point at a different table.
 */
public final class AppConfig {

    private static final Logger log = LoggerFactory.getLogger(AppConfig.class);

    /** BigQuery identifiers are interpolated into SQL, so they are whitelisted, never escaped. */
    private static final Pattern SAFE_IDENTIFIER = Pattern.compile("^[A-Za-z_][A-Za-z0-9_-]*$");
    private static final Pattern SAFE_COLUMN = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]*$");

    private final Properties props;

    // --- server ---
    private final String serverHost;
    private final int serverPort;
    private final int serverThreads;
    private final int serverStopDelaySeconds;
    private final List<String> corsAllowedOrigins;
    private final String staticDir;

    // --- bigquery identity ---
    private final String projectId;
    private final String dataset;
    private final String table;
    private final String location;
    private final String credentialsPath;

    // --- bigquery schema mapping ---
    private final String banColumn;
    private final String banColumnType;
    private final BanMatchMode banMatchMode;
    private final String verdictColumn;
    private final String healthyVerdict;
    private final VerdictFormat verdictFormat;
    private final boolean nullVerdictIsHealthy;

    // --- account status recon (OM vs C360 vs BRIM) ---
    private final String accountStatusTable;
    private final String accountStatusBanColumn;
    private final String accountStatusOmColumn;
    private final String accountStatusC360Column;
    private final String accountStatusBrimColumn;

    // --- ServiceNow OM -> C360 account status sync ---
    private final boolean serviceNowEnabled;
    private final String serviceNowBaseUrl;
    private final String serviceNowSyncPath;
    private final String serviceNowUsername;
    private final String serviceNowPassword;
    private final int serviceNowTimeoutMs;
    private final boolean serviceNowVerifyBeforeSync;

    // --- query execution ---
    private final int maxBans;
    private final int maxRows;
    private final long queryTimeoutMs;
    private final boolean verifyOnStartup;

    public enum BanMatchMode {
        /** Compare the column as stored. Preserves partition/cluster pruning. */
        EXACT,
        /** Compare {@code UPPER(TRIM(CAST(col AS STRING)))}. Survives case/whitespace drift. */
        NORMALIZED
    }

    public enum VerdictFormat {
        /** Literal match against {@code bigquery.healthyVerdict}, then numeric "== 100". */
        AUTO,
        /** Strictly a string comparison against {@code bigquery.healthyVerdict}. */
        LITERAL,
        /**
         * The value <em>starts with</em> {@code bigquery.healthyVerdict}, case-insensitively.
         * For verdict columns that hold a sentence, e.g.
         * {@code "100% Account, product, feature matches"} against a healthy value of {@code "100%"}.
         */
        PREFIX,
        /** Numeric, where 100 means healthy ("85%", "100", 99.5). */
        PERCENT,
        /** Numeric ratio, where 1.0 means healthy (0.85, 1.0). */
        FRACTION
    }

    private AppConfig(Properties props) {
        this.props = props;

        this.serverHost = str("server.host", "127.0.0.1");
        this.serverPort = intVal("server.port", 8787, 1, 65535);
        this.serverThreads = intVal("server.threads", 16, 1, 512);
        this.serverStopDelaySeconds = intVal("server.stopDelaySeconds", 5, 0, 300);
        this.corsAllowedOrigins = list("cors.allowedOrigins", "*");
        this.staticDir = str("static.dir", "../Frontend/dist");

        // The reconciliation runs live queries against the warehouse, so only the *billing* project
        // is required — that is where the jobs run and what they are charged to. dataset/table are
        // no longer read from; they are kept because the CSV loader tool still writes to them.
        this.projectId = required("bigquery.projectId");
        this.dataset = str("bigquery.dataset", "");
        this.table = str("bigquery.table", "");
        this.location = str("bigquery.location", "US");
        this.credentialsPath = str("bigquery.credentialsPath",
                System.getenv("GOOGLE_APPLICATION_CREDENTIALS") == null
                        ? ""
                        : System.getenv("GOOGLE_APPLICATION_CREDENTIALS"));

        this.banColumn = requiredColumn("bigquery.banColumn");
        this.banColumnType = str("bigquery.banColumnType", "STRING").toUpperCase(Locale.ROOT);
        this.banMatchMode = enumVal("bigquery.banMatchMode", BanMatchMode.class, BanMatchMode.NORMALIZED);
        this.verdictColumn = requiredColumn("bigquery.verdictColumn");
        this.healthyVerdict = str("bigquery.healthyVerdict", "100%");
        this.verdictFormat = enumVal("bigquery.verdictFormat", VerdictFormat.class, VerdictFormat.AUTO);
        this.nullVerdictIsHealthy = boolVal("bigquery.nullVerdictIsHealthy", false);

        this.accountStatusTable = str("bigquery.accountStatusTable", "account_status");
        this.accountStatusBanColumn = column("bigquery.accountStatus.banColumn", "Billing_Account_Number");
        this.accountStatusOmColumn = column("bigquery.accountStatus.omColumn", "OM_Account_Status");
        this.accountStatusC360Column = column("bigquery.accountStatus.c360Column", "C360_Account_Status");
        this.accountStatusBrimColumn = column("bigquery.accountStatus.brimColumn", "BRIM_Account_Status");

        this.serviceNowEnabled = boolVal("servicenow.enabled", true);
        this.serviceNowBaseUrl = trimTrailingSlash(str("servicenow.baseUrl", ""));
        this.serviceNowSyncPath = str("servicenow.syncPath", "/api/fobr/data_recon/om_c360_sync/{ban}");
        this.serviceNowUsername = str("servicenow.username", "");
        this.serviceNowPassword = str("servicenow.password", "");
        this.serviceNowTimeoutMs = intVal("servicenow.timeoutSeconds", 60, 1, 600) * 1000;
        this.serviceNowVerifyBeforeSync = boolVal("servicenow.verifyBeforeSync", true);

        this.maxBans = intVal("query.maxBans", 1000, 1, 100_000);
        this.maxRows = intVal("query.maxRows", 10_000, 1, 1_000_000);
        this.queryTimeoutMs = intVal("query.timeoutSeconds", 120, 1, 3600) * 1000L;
        this.verifyOnStartup = boolVal("bigquery.verifyOnStartup", true);

        validateIdentifiers();
    }

    /** Loads configuration from all sources and validates it. */
    public static AppConfig load() {
        Properties merged = new Properties();

        // 4. classpath defaults
        try (InputStream in = AppConfig.class.getResourceAsStream("/application.properties")) {
            if (in != null) {
                try (Reader r = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                    merged.load(r);
                }
                log.debug("Loaded classpath defaults from /application.properties");
            }
        } catch (IOException e) {
            throw new ConfigurationException("Unable to read bundled /application.properties", e);
        }

        // 3. external file next to the working directory (overrides classpath)
        Path external = Path.of(System.getProperty("config.file", "application.properties"));
        if (Files.isRegularFile(external)) {
            Properties ext = new Properties();
            try (Reader r = Files.newBufferedReader(external, StandardCharsets.UTF_8)) {
                ext.load(r);
            } catch (IOException e) {
                throw new ConfigurationException("Unable to read " + external.toAbsolutePath(), e);
            }
            merged.putAll(ext);
            log.info("Loaded configuration overrides from {}", external.toAbsolutePath());
        } else {
            log.info("No external {} found; using bundled defaults plus environment", external.toAbsolutePath());
        }

        return new AppConfig(merged);
    }

    // ------------------------------------------------------------------ lookup

    private String raw(String key) {
        String sys = System.getProperty(key);
        if (isSet(sys)) {
            return sys.trim();
        }
        String env = System.getenv(envName(key));
        if (isSet(env)) {
            return env.trim();
        }
        String file = props.getProperty(key);
        return isSet(file) ? file.trim() : null;
    }

    /** {@code bigquery.banColumn} -> {@code BIGQUERY_BAN_COLUMN} */
    static String envName(String key) {
        StringBuilder sb = new StringBuilder(key.length() + 8);
        for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            if (c == '.' || c == '-') {
                sb.append('_');
            } else if (Character.isUpperCase(c) && i > 0 && Character.isLowerCase(key.charAt(i - 1))) {
                sb.append('_').append(c);
            } else {
                sb.append(Character.toUpperCase(c));
            }
        }
        return sb.toString();
    }

    private static boolean isSet(String v) {
        return v != null && !v.isBlank();
    }

    private String str(String key, String fallback) {
        String v = raw(key);
        return v == null ? fallback : v;
    }

    private String required(String key) {
        String v = raw(key);
        if (v == null) {
            throw new ConfigurationException(
                    "Missing required setting '" + key + "'. Set it in application.properties, "
                            + "or pass -D" + key + "=<value>, or export " + envName(key) + "=<value>.");
        }
        return v;
    }

    private String requiredColumn(String key) {
        String v = required(key);
        if (!SAFE_COLUMN.matcher(v).matches()) {
            throw new ConfigurationException(
                    "Setting '" + key + "' must be a plain BigQuery column name matching [A-Za-z_][A-Za-z0-9_]* "
                            + "but was '" + v + "'.");
        }
        return v;
    }

    /** Like {@link #requiredColumn} but with a default, for settings that ship a working value. */
    private String column(String key, String fallback) {
        String v = str(key, fallback);
        if (!SAFE_COLUMN.matcher(v).matches()) {
            throw new ConfigurationException(
                    "Setting '" + key + "' must be a plain BigQuery column name matching [A-Za-z_][A-Za-z0-9_]* "
                            + "but was '" + v + "'.");
        }
        return v;
    }

    private int intVal(String key, int fallback, int min, int max) {
        String v = raw(key);
        if (v == null) {
            return fallback;
        }
        int parsed;
        try {
            parsed = Integer.parseInt(v);
        } catch (NumberFormatException e) {
            throw new ConfigurationException("Setting '" + key + "' must be an integer but was '" + v + "'.");
        }
        if (parsed < min || parsed > max) {
            throw new ConfigurationException(
                    "Setting '" + key + "' must be between " + min + " and " + max + " but was " + parsed + ".");
        }
        return parsed;
    }

    private boolean boolVal(String key, boolean fallback) {
        String v = raw(key);
        return v == null ? fallback : Boolean.parseBoolean(v);
    }

    private <E extends Enum<E>> E enumVal(String key, Class<E> type, E fallback) {
        String v = raw(key);
        if (v == null) {
            return fallback;
        }
        try {
            return Enum.valueOf(type, v.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new ConfigurationException("Setting '" + key + "' must be one of "
                    + Arrays.toString(type.getEnumConstants()) + " but was '" + v + "'.");
        }
    }

    private List<String> list(String key, String fallback) {
        String v = str(key, fallback);
        List<String> out = new ArrayList<>();
        for (String part : v.split(",")) {
            String t = part.trim();
            if (!t.isEmpty()) {
                out.add(t);
            }
        }
        return List.copyOf(out);
    }

    /** Keeps {@code servicenow.baseUrl} and {@code servicenow.syncPath} from doubling the slash. */
    private static String trimTrailingSlash(String value) {
        String v = value.trim();
        while (v.endsWith("/")) {
            v = v.substring(0, v.length() - 1);
        }
        return v;
    }

    /**
     * The ServiceNow leg is optional: a deployment with no instance configured still runs, and the
     * resolve endpoint answers with a clear 503 instead of failing at boot. But a
     * <em>half</em>-configured instance is always a mistake, so that fails loudly here.
     */
    private void validateServiceNow() {
        if (!serviceNowEnabled || serviceNowBaseUrl.isBlank()) {
            return;
        }
        if (!serviceNowBaseUrl.startsWith("http://") && !serviceNowBaseUrl.startsWith("https://")) {
            throw new ConfigurationException("servicenow.baseUrl must start with http:// or https:// but was '"
                    + serviceNowBaseUrl + "'.");
        }
        if (!serviceNowSyncPath.startsWith("/")) {
            throw new ConfigurationException("servicenow.syncPath must start with '/' but was '"
                    + serviceNowSyncPath + "'.");
        }
        if (!serviceNowSyncPath.contains("{ban}")) {
            throw new ConfigurationException("servicenow.syncPath must contain the {ban} placeholder so the "
                    + "account number can be substituted, but was '" + serviceNowSyncPath + "'.");
        }
        if (serviceNowUsername.isBlank() || serviceNowPassword.isBlank()) {
            throw new ConfigurationException("servicenow.baseUrl is set but servicenow.username / "
                    + "servicenow.password are not. Set both, or clear servicenow.baseUrl to disable the "
                    + "ServiceNow sync.");
        }
    }

    private void validateIdentifiers() {
        validateServiceNow();
        checkIdentifier("bigquery.projectId", projectId);
        if (!dataset.isBlank()) {
            checkIdentifier("bigquery.dataset", dataset);
        }
        if (!table.isBlank()) {
            checkIdentifier("bigquery.table", table);
        }
        if (!accountStatusTable.isBlank()) {
            checkIdentifier("bigquery.accountStatusTable", accountStatusTable);
        }
        if (!SAFE_IDENTIFIER.matcher(location).matches()) {
            throw new ConfigurationException("bigquery.location '" + location + "' is not a valid region name.");
        }
    }

    private static void checkIdentifier(String key, String value) {
        // Project ids legitimately contain dots (domain-scoped) and dashes.
        for (String segment : value.split("\\.")) {
            if (!SAFE_IDENTIFIER.matcher(segment).matches()) {
                throw new ConfigurationException(
                        "Setting '" + key + "' contains characters that are not valid in a BigQuery identifier: '"
                                + value + "'.");
            }
        }
    }

    // ------------------------------------------------------------------ getters

    public String serverHost() { return serverHost; }
    public int serverPort() { return serverPort; }
    public int serverThreads() { return serverThreads; }
    public int serverStopDelaySeconds() { return serverStopDelaySeconds; }
    public List<String> corsAllowedOrigins() { return corsAllowedOrigins; }
    public String staticDir() { return staticDir; }

    public String projectId() { return projectId; }
    public String dataset() { return dataset; }
    public String table() { return table; }
    public String location() { return location; }
    public String credentialsPath() { return credentialsPath; }

    public String banColumn() { return banColumn; }
    public String banColumnType() { return banColumnType; }
    public BanMatchMode banMatchMode() { return banMatchMode; }
    public String verdictColumn() { return verdictColumn; }
    public String healthyVerdict() { return healthyVerdict; }
    public VerdictFormat verdictFormat() { return verdictFormat; }
    public boolean nullVerdictIsHealthy() { return nullVerdictIsHealthy; }

    /**
     * Retained switch for the OM vs C360 vs BRIM account-status check; blank disables it. The
     * check now runs {@code sql/account_status_recon.sql} rather than reading this table, but the
     * setting is still how a deployment turns the second check off.
     */
    public String accountStatusTable() { return accountStatusTable; }

    /** True when the second, account-status check should run alongside the product/feature one. */
    public boolean accountStatusCheckEnabled() { return !accountStatusTable.isBlank(); }
    public String accountStatusBanColumn() { return accountStatusBanColumn; }
    public String accountStatusOmColumn() { return accountStatusOmColumn; }
    public String accountStatusC360Column() { return accountStatusC360Column; }
    public String accountStatusBrimColumn() { return accountStatusBrimColumn; }

    /** ServiceNow instance root, e.g. {@code https://brightspeedtsmnonprod1.service-now.com}. */
    public String serviceNowBaseUrl() { return serviceNowBaseUrl; }
    /** Scripted REST path with a {@code {ban}} placeholder for the account number. */
    public String serviceNowSyncPath() { return serviceNowSyncPath; }
    public String serviceNowUsername() { return serviceNowUsername; }
    public String serviceNowPassword() { return serviceNowPassword; }
    public int serviceNowTimeoutMs() { return serviceNowTimeoutMs; }
    /** When true, the OM/C360 mismatch is re-read from BigQuery before the flow is triggered. */
    public boolean serviceNowVerifyBeforeSync() { return serviceNowVerifyBeforeSync; }

    /** True only when the sync can actually be attempted: enabled, with an instance and credentials. */
    public boolean serviceNowConfigured() {
        return serviceNowEnabled
                && !serviceNowBaseUrl.isBlank()
                && !serviceNowUsername.isBlank()
                && !serviceNowPassword.isBlank();
    }

    /** The full sync URL for one account. Never logged with credentials attached. */
    public String serviceNowSyncUrl(String ban) {
        return serviceNowBaseUrl + serviceNowSyncPath.replace("{ban}", ban);
    }

    public int maxBans() { return maxBans; }
    public int maxRows() { return maxRows; }
    public long queryTimeoutMs() { return queryTimeoutMs; }
    public boolean verifyOnStartup() { return verifyOnStartup; }

    /** Fully-qualified, back-tick quoted table reference for use inside SQL. */
    public String qualifiedTable() {
        return "`" + projectId + "." + dataset + "." + table + "`";
    }

    /** Fully-qualified, back-tick quoted account-status table reference for use inside SQL. */
    public String qualifiedAccountStatusTable() {
        return "`" + projectId + "." + dataset + "." + accountStatusTable + "`";
    }

    /** One-line summary written to the log at boot. Never includes credentials. */
    public String describe() {
        return """
                server        : http://%s:%d
                source        : live queries — sql/product_feature_recon.sql, sql/account_status_recon.sql
                billing project: %s
                location      : %s
                credentials   : %s
                ban column    : %s (%s, match=%s)
                verdict column: %s (healthy='%s', format=%s, nullIsHealthy=%s)
                status check  : %s (%s vs %s vs %s)
                servicenow    : %s
                limits        : maxBans=%d maxRows=%d timeout=%ds
                static dir    : %s"""
                .formatted(serverHost, serverPort,
                        projectId,
                        location,
                        credentialsPath.isBlank() ? "<none configured>" : credentialsPath,
                        banColumn, banColumnType, banMatchMode,
                        verdictColumn, healthyVerdict, verdictFormat, nullVerdictIsHealthy,
                        accountStatusCheckEnabled() ? "enabled" : "<disabled>",
                        accountStatusOmColumn, accountStatusC360Column, accountStatusBrimColumn,
                        // The password is never rendered; the username is, because "wrong account"
                        // is the most common cause of a 401 from the instance.
                        serviceNowConfigured()
                                ? serviceNowSyncUrl("{ban}") + " as " + serviceNowUsername
                                : "<disabled>",
                        maxBans, maxRows, queryTimeoutMs / 1000,
                        staticDir);
    }
}
