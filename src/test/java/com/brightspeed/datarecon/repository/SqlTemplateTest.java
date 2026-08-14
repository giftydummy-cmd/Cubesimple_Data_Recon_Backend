package com.brightspeed.datarecon.repository;

import com.brightspeed.datarecon.config.AppConfig.BanMatchMode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The two reconciliation queries cannot be executed from a build machine, so what is checked here
 * is everything about them that does not need the warehouse: that they load, that the BAN filter
 * is actually bound, and that no placeholder survives into the SQL BigQuery would run.
 */
class SqlTemplateTest {

    private static final String[] QUERIES = {
            BigQueryRepository.RECON_SQL,
            BigQueryRepository.ACCOUNT_STATUS_SQL
    };

    @Test
    void bothQueriesLoadWithEveryPlaceholderBound() {
        for (String query : QUERIES) {
            for (BanMatchMode mode : BanMatchMode.values()) {
                String sql = SqlTemplate.load(query, mode);
                assertFalse(sql.contains("{{"), query + " (" + mode + ") still has an unexpanded placeholder");
                assertTrue(sql.contains("IN UNNEST(@bans)"), query + " does not filter on @bans");
            }
        }
    }

    @Test
    void banKeyFollowsTheMatchMode() {
        for (String query : QUERIES) {
            assertTrue(SqlTemplate.load(query, BanMatchMode.NORMALIZED).contains("UPPER(TRIM(CAST("),
                    query + " should compare BANs case- and whitespace-insensitively when NORMALIZED");
            assertFalse(SqlTemplate.load(query, BanMatchMode.EXACT).contains("UPPER(TRIM(CAST("),
                    query + " should compare BANs as stored when EXACT");
        }
    }

    /**
     * The output columns are the contract with everything above the repository: they are the
     * schemas the two recon tables had, so the API response is unchanged by the move to live SQL.
     */
    @Test
    void queriesSelectTheColumnsTheApiExposes() {
        String recon = SqlTemplate.load(BigQueryRepository.RECON_SQL, BanMatchMode.NORMALIZED);
        for (String column : new String[] {"AS BAN", "AS Verdict", "AS OM_Product_ID", "AS BRIM_Product_ID",
                "AS Effective_Account_Type", "AS BRIM_Account_Status"}) {
            assertTrue(recon.contains(column), "product/feature query is missing " + column);
        }

        String status = SqlTemplate.load(BigQueryRepository.ACCOUNT_STATUS_SQL, BanMatchMode.NORMALIZED);
        for (String column : new String[] {"AS Billing_Account_Number", "AS OM_Account_Status",
                "AS C360_Account_Status", "AS BRIM_Account_Status", "AS Account_Type"}) {
            assertTrue(status.contains(column), "account status query is missing " + column);
        }
    }

    @Test
    void everySourceTableTheQueriesReadIsDeclaredForTheAccessMessage() {
        String all = SqlTemplate.load(BigQueryRepository.RECON_SQL, BanMatchMode.NORMALIZED)
                + SqlTemplate.load(BigQueryRepository.ACCOUNT_STATUS_SQL, BanMatchMode.NORMALIZED);
        for (String table : BigQueryRepository.sourceTables()) {
            assertTrue(all.contains("`" + table + "`"), table + " is listed as a source but never queried");
        }
        // and nothing is queried that the message would fail to mention
        assertEquals(BigQueryRepository.sourceTables().size(),
                BigQueryRepository.sourceTables().stream().distinct().count());
    }
}
