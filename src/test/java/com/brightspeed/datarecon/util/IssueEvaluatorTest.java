package com.brightspeed.datarecon.util;

import com.brightspeed.datarecon.config.AppConfig;
import com.brightspeed.datarecon.model.IssueType;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plain unit tests. Deliberately no {@code @SpringBootTest}: booting the context would create the
 * BigQuery client and run the startup connectivity query, which must not happen during a build.
 *
 * <p>The BigQuery identity is supplied as system properties, which outrank both the external and
 * the bundled {@code application.properties}, so the tests do not depend on how this machine
 * happens to be configured.
 */
class IssueEvaluatorTest {

    private static final List<String> IDENTITY_KEYS =
            List.of("bigquery.projectId", "bigquery.dataset", "bigquery.table");

    private static IssueEvaluator evaluator;

    @BeforeAll
    static void pointAtATestTable() {
        System.setProperty("bigquery.projectId", "test-project");
        System.setProperty("bigquery.dataset", "recon");
        System.setProperty("bigquery.table", "updated_three_issues");
        evaluator = new IssueEvaluator(AppConfig.load());
    }

    @AfterAll
    static void restore() {
        IDENTITY_KEYS.forEach(System::clearProperty);
    }

    /** A row that passes all three rules, which subsequent tests break one field at a time. */
    private static Map<String, Object> cleanRow() {
        Map<String, Object> row = new HashMap<>();
        row.put("BAN", "313497356");
        row.put("Status", "Match Found");
        row.put("FC_Status_Clean", "Active");
        row.put("Brim_FC_State", "ACTIVE");
        row.put("OM_Feature_Code", "L40AFVGF");
        row.put("BRIM_Feature_Code", "L40AFVGF");
        return row;
    }

    @Test
    void aFullyMatchedRowRaisesNothing() {
        assertTrue(evaluator.evaluate(cleanRow()).isEmpty());
    }

    /**
     * The reason every comparison is case-insensitive: OM stores {@code Active} and BRIM stores
     * {@code ACTIVE} for the same state. A literal comparison would report all 25,750 rows of the
     * real table as a state mismatch.
     */
    @Test
    void stateComparisonIgnoresCaseAndWhitespace() {
        Map<String, Object> row = cleanRow();
        row.put("FC_Status_Clean", "  inactive ");
        row.put("Brim_FC_State", "INACTIVE");
        assertTrue(evaluator.evaluate(row).isEmpty());
    }

    @Test
    void statusOtherThanMatchFoundIsAProductIdMismatch() {
        Map<String, Object> row = cleanRow();
        row.put("Status", "No Match Found");
        assertEquals(List.of(IssueType.PRODUCT_ID_MISMATCH), evaluator.evaluate(row));
    }

    @Test
    void differingFeatureStatesAreAStateMismatch() {
        Map<String, Object> row = cleanRow();
        row.put("Brim_FC_State", "INACTIVE");
        assertEquals(List.of(IssueType.FEATURE_CODE_STATE_MISMATCH), evaluator.evaluate(row));
    }

    @Test
    void differingFeatureCodesAreAFeatureCodeMismatch() {
        Map<String, Object> row = cleanRow();
        row.put("BRIM_Feature_Code", "JA6746");
        assertEquals(List.of(IssueType.FEATURE_CODE_MISMATCH), evaluator.evaluate(row));
    }

    /** A value on one side and nothing on the other is the discrepancy, not an absence of one. */
    @Test
    void blankOnOneSideOnlyIsAMismatch() {
        Map<String, Object> row = cleanRow();
        row.put("BRIM_Feature_Code", "");
        assertEquals(List.of(IssueType.FEATURE_CODE_MISMATCH), evaluator.evaluate(row));

        Map<String, Object> nullSide = cleanRow();
        nullSide.put("Brim_FC_State", null);
        assertEquals(List.of(IssueType.FEATURE_CODE_STATE_MISMATCH), evaluator.evaluate(nullSide));
    }

    /** Nothing on either side means the two systems have nothing to disagree about. */
    @Test
    void blankOnBothSidesIsNotAMismatch() {
        Map<String, Object> row = cleanRow();
        row.put("FC_Status_Clean", "");
        row.put("Brim_FC_State", null);
        assertTrue(evaluator.evaluate(row).isEmpty());
    }

    /**
     * The case the UI has to handle: one BAN, one row, several findings. In the real table the
     * 5,518 unmatched rows all look like this.
     */
    @Test
    void oneRowCanRaiseAllThreeIssues() {
        Map<String, Object> row = cleanRow();
        row.put("Status", "No Match Found");
        row.put("Brim_FC_State", "");
        row.put("BRIM_Feature_Code", "");
        assertEquals(
                List.of(IssueType.PRODUCT_ID_MISMATCH,
                        IssueType.FEATURE_CODE_STATE_MISMATCH,
                        IssueType.FEATURE_CODE_MISMATCH),
                evaluator.evaluate(row));
    }

    /** A column the table does not have must not silently disappear from the compact view. */
    @Test
    void compactColumnsAreFilteredToWhatTheTableActuallyHas() {
        List<String> available = List.of("BAN", "OM_Feature_Code", "BRIM_Feature_Code", "Feature_Name");
        List<String> compact = evaluator.compactColumnsFor(IssueType.FEATURE_CODE_MISMATCH, available);

        assertTrue(compact.contains("OM_Feature_Code"));
        assertTrue(compact.contains("BRIM_Feature_Code"));
        assertEquals("BAN", compact.get(0));
        assertTrue(available.containsAll(compact), "compact columns must be a subset of the schema");
    }
}
