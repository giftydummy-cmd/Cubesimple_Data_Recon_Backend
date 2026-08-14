package com.brightspeed.datarecon.repository;

import com.brightspeed.datarecon.config.AppConfig.BanMatchMode;
import com.brightspeed.datarecon.exception.ConfigurationException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Loads a reconciliation query from the classpath and binds it to the configured BAN match mode.
 *
 * <p>The two queries are long enough that keeping them in {@code .sql} files rather than Java text
 * blocks is the difference between an analyst being able to review them and not. They are read once
 * at startup, so a malformed file fails the same way a malformed setting does — loudly, at boot.
 *
 * <p>Each file writes its BAN comparisons as <code>{{BAN_KEY:&lt;expression&gt;}}</code>. That token
 * is the one place {@code bigquery.banMatchMode} reaches the SQL: NORMALIZED expands to
 * {@code UPPER(TRIM(CAST(expr AS STRING)))}, EXACT to {@code CAST(expr AS STRING)}. The BAN values
 * themselves are never substituted — they stay a named {@code @bans} array parameter.
 */
final class SqlTemplate {

    /** Matches {@code {{BAN_KEY:some.column}}}. The expression may not itself contain a brace. */
    private static final Pattern BAN_KEY = Pattern.compile("\\{\\{BAN_KEY:([^{}]+)}}");

    private SqlTemplate() {
    }

    /**
     * @param resource classpath path, e.g. {@code /sql/product_feature_recon.sql}
     * @param mode     how the BAN column is compared against the {@code @bans} parameter
     * @return the query, ready to execute
     */
    static String load(String resource, BanMatchMode mode) {
        String sql = read(resource);

        Matcher matcher = BAN_KEY.matcher(sql);
        StringBuilder out = new StringBuilder(sql.length());
        while (matcher.find()) {
            String expression = matcher.group(1).trim();
            matcher.appendReplacement(out, Matcher.quoteReplacement(banKey(expression, mode)));
        }
        matcher.appendTail(out);

        String bound = out.toString();
        if (!bound.contains("@bans")) {
            throw new ConfigurationException(resource + " does not reference the @bans parameter, so it "
                    + "would return every account in the warehouse. Refusing to run it.");
        }
        return bound;
    }

    /** The comparable form of a BAN, matching what {@code BanUtil} did to the requested list. */
    private static String banKey(String expression, BanMatchMode mode) {
        return switch (mode) {
            // Survives case and whitespace drift between the pasted list and the warehouse.
            case NORMALIZED -> "UPPER(TRIM(CAST(" + expression + " AS STRING)))";
            // Compared as stored: keeps partition and cluster pruning intact on large tables.
            case EXACT -> "CAST(" + expression + " AS STRING)";
        };
    }

    private static String read(String resource) {
        try (InputStream in = SqlTemplate.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new ConfigurationException("Query file " + resource + " is missing from the jar. "
                        + "It should be under src/main/resources" + resource + ".");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new ConfigurationException("Unable to read query file " + resource, e);
        }
    }
}
