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

    // --- the three issue rules ---
    private final String statusColumn;
    private final String statusMatchValue;
    private final String fcStatusColumn;
    private final String brimFcStateColumn;
    private final String omFeatureCodeColumn;
    private final String brimFeatureCodeColumn;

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

    private AppConfig(Properties props) {
        this.props = props;

        this.serverHost = str("server.host", "127.0.0.1");
        this.serverPort = intVal("server.port", 8787, 1, 65535);
        this.serverThreads = intVal("server.threads", 16, 1, 512);
        this.serverStopDelaySeconds = intVal("server.stopDelaySeconds", 5, 0, 300);
        this.corsAllowedOrigins = list("cors.allowedOrigins", "*");
        this.staticDir = str("static.dir", "../Frontend/dist");

        this.projectId = required("bigquery.projectId");
        this.dataset = required("bigquery.dataset");
        this.table = required("bigquery.table");
        this.location = str("bigquery.location", "US");
        this.credentialsPath = str("bigquery.credentialsPath",
                System.getenv("GOOGLE_APPLICATION_CREDENTIALS") == null
                        ? ""
                        : System.getenv("GOOGLE_APPLICATION_CREDENTIALS"));

        this.banColumn = requiredColumn("bigquery.banColumn");
        this.banColumnType = str("bigquery.banColumnType", "STRING").toUpperCase(Locale.ROOT);
        this.banMatchMode = enumVal("bigquery.banMatchMode", BanMatchMode.class, BanMatchMode.NORMALIZED);

        this.statusColumn = column("bigquery.issue.statusColumn", "Status");
        // Not a column name, so it is free text: it is compared, never interpolated into SQL.
        this.statusMatchValue = str("bigquery.issue.statusMatchValue", "Match Found");
        this.fcStatusColumn = column("bigquery.issue.fcStatusColumn", "FC_Status_Clean");
        this.brimFcStateColumn = column("bigquery.issue.brimFcStateColumn", "Brim_FC_State");
        this.omFeatureCodeColumn = column("bigquery.issue.omFeatureCodeColumn", "OM_Feature_Code");
        this.brimFeatureCodeColumn = column("bigquery.issue.brimFeatureCodeColumn", "BRIM_Feature_Code");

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

    private void validateIdentifiers() {
        checkIdentifier("bigquery.projectId", projectId);
        checkIdentifier("bigquery.dataset", dataset);
        checkIdentifier("bigquery.table", table);
        if (statusMatchValue.isBlank()) {
            throw new ConfigurationException("bigquery.issue.statusMatchValue must not be blank — it is the "
                    + "value of '" + statusColumn + "' that means the product matched.");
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

    /** Issue 1: the column whose value is compared against {@link #statusMatchValue()}. */
    public String statusColumn() { return statusColumn; }
    /** The one value of {@link #statusColumn()} that means "the product matched" — anything else is an issue. */
    public String statusMatchValue() { return statusMatchValue; }
    /** Issue 2: OM's feature state, compared case-insensitively against {@link #brimFcStateColumn()}. */
    public String fcStatusColumn() { return fcStatusColumn; }
    /** Issue 2: BRIM's feature state. */
    public String brimFcStateColumn() { return brimFcStateColumn; }
    /** Issue 3: OM's feature code, compared case-insensitively against {@link #brimFeatureCodeColumn()}. */
    public String omFeatureCodeColumn() { return omFeatureCodeColumn; }
    /** Issue 3: BRIM's feature code. */
    public String brimFeatureCodeColumn() { return brimFeatureCodeColumn; }

    public int maxBans() { return maxBans; }
    public int maxRows() { return maxRows; }
    public long queryTimeoutMs() { return queryTimeoutMs; }
    public boolean verifyOnStartup() { return verifyOnStartup; }

    /** Fully-qualified, back-tick quoted table reference for use inside SQL. */
    public String qualifiedTable() {
        return "`" + projectId + "." + dataset + "." + table + "`";
    }

    /** One-line summary written to the log at boot. Never includes credentials. */
    public String describe() {
        return """
                server        : http://%s:%d
                table         : %s
                location      : %s
                credentials   : %s
                ban column    : %s (%s, match=%s)
                product issue : %s == '%s'
                fc state issue: %s vs %s
                feature issue : %s vs %s
                limits        : maxBans=%d maxRows=%d timeout=%ds
                static dir    : %s"""
                .formatted(serverHost, serverPort,
                        projectId + "." + dataset + "." + table,
                        location,
                        credentialsPath.isBlank() ? "<none configured>" : credentialsPath,
                        banColumn, banColumnType, banMatchMode,
                        statusColumn, statusMatchValue,
                        fcStatusColumn, brimFcStateColumn,
                        omFeatureCodeColumn, brimFeatureCodeColumn,
                        maxBans, maxRows, queryTimeoutMs / 1000,
                        staticDir);
    }
}
