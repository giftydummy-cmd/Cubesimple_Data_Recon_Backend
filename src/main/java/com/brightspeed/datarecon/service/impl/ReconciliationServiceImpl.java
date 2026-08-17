package com.brightspeed.datarecon.service.impl;

import com.brightspeed.datarecon.config.AppConfig;
import com.brightspeed.datarecon.config.AppConfig.BanMatchMode;
import com.brightspeed.datarecon.dto.CheckBansResponse;
import com.brightspeed.datarecon.dto.IssueGroup;
import com.brightspeed.datarecon.exception.ConfigurationException;
import com.brightspeed.datarecon.exception.ValidationException;
import com.brightspeed.datarecon.model.IssueType;
import com.brightspeed.datarecon.model.QueryOutcome;
import com.brightspeed.datarecon.repository.BigQueryRepository;
import com.brightspeed.datarecon.service.ReconciliationService;
import com.brightspeed.datarecon.util.BanUtil;
import com.brightspeed.datarecon.util.IssueEvaluator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The reconciliation rule, in one place:
 * <ol>
 *   <li>normalise and validate the requested BANs;</li>
 *   <li>fetch their rows from the single issue table;</li>
 *   <li>run all three rules over every row;</li>
 *   <li>return <em>only</em> the rows that raised at least one, grouped by issue.</li>
 * </ol>
 *
 * <p>Clean rows are counted and dropped inside this method — they never reach the controller, so
 * there is no path by which a fully reconciled row can appear in the UI. A row raising two issues
 * is emitted under both groups, because the operator works one issue at a time.
 *
 * <p>All three rules are evaluated in Java rather than pushed into the WHERE clause. The rules are
 * then defined exactly once ({@link IssueEvaluator}), and the same result set still yields honest
 * "clean rows" and "BAN not in the table" counts — both of which a filtering query would destroy.
 */
@Service
public class ReconciliationServiceImpl implements ReconciliationService {

    private static final Logger log = LoggerFactory.getLogger(ReconciliationServiceImpl.class);

    /**
     * Key added to every returned row listing all the issue codes that row raised. Underscored so
     * it cannot collide with a BigQuery column name, and absent from {@code columns}, so it never
     * appears as a column in the UI's table — it is there so a row shown under one issue can say
     * that it also has the other two.
     */
    public static final String ISSUE_CODES_KEY = "_issues";

    private final BigQueryRepository repository;
    private final AppConfig config;
    private final IssueEvaluator evaluator;

    public ReconciliationServiceImpl(BigQueryRepository repository, AppConfig config) {
        this.repository = repository;
        this.config = config;
        this.evaluator = new IssueEvaluator(config);
    }

    @Override
    public CheckBansResponse check(List<String> requestedBans) {
        List<String> cleaned = BanUtil.clean(requestedBans);
        validate(cleaned);

        // The repository compares against the same form we send, so both sides must agree.
        List<String> queryBans = config.banMatchMode() == BanMatchMode.NORMALIZED
                ? BanUtil.normalizeAll(cleaned)
                : cleaned;

        QueryOutcome outcome = repository.fetchByBans(queryBans);
        assertColumnsPresent(outcome.columns());

        // Insertion order is the enum's declaration order, so the console always lists the three
        // issues in the same sequence no matter which of them the data happens to raise.
        Map<IssueType, List<Map<String, Object>>> byIssue = new EnumMap<>(IssueType.class);
        Map<IssueType, Set<String>> bansByIssue = new EnumMap<>(IssueType.class);
        for (IssueType type : IssueType.values()) {
            byIssue.put(type, new ArrayList<>());
            bansByIssue.put(type, new HashSet<>());
        }

        Set<String> foundBans = new HashSet<>();
        Set<String> affectedBans = new HashSet<>();
        int cleanRows = 0;

        for (Map<String, Object> row : outcome.rows()) {
            String ban = BanUtil.normalize(textOf(row.get(config.banColumn())));
            foundBans.add(ban);

            List<IssueType> issues = evaluator.evaluate(row);
            if (issues.isEmpty()) {
                cleanRows++;             // counted, then deliberately discarded
                continue;
            }
            affectedBans.add(ban);

            // One enriched copy shared by every group this row lands in, so the row carries its
            // full set of findings wherever it is shown. The source row is left untouched.
            Map<String, Object> enriched = new LinkedHashMap<>(row);
            enriched.put(ISSUE_CODES_KEY, issues.stream().map(IssueType::code).toList());

            for (IssueType type : issues) {
                byIssue.get(type).add(enriched);
                bansByIssue.get(type).add(ban);
            }
        }

        List<IssueGroup> groups = new ArrayList<>(IssueType.values().length);
        int totalIssues = 0;
        for (IssueType type : IssueType.values()) {
            List<Map<String, Object>> rows = byIssue.get(type);
            if (rows.isEmpty()) {
                continue;                // an issue nobody has is not a section worth rendering
            }
            totalIssues += rows.size();
            groups.add(new IssueGroup(
                    type.code(),
                    type.title(),
                    type.summary(),
                    evaluator.ruleFor(type),
                    type.severity(),
                    evaluator.compactColumnsFor(type, outcome.columns()),
                    rows.size(),
                    bansByIssue.get(type).size(),
                    List.copyOf(rows)));
        }

        List<String> missing = new ArrayList<>();
        for (String ban : cleaned) {
            if (!foundBans.contains(BanUtil.normalize(ban))) {
                missing.add(ban);
            }
        }

        log.info("Checked {} BAN(s): {} issue row(s) across {} group(s), {} BAN(s) affected, "
                        + "{} clean row(s) suppressed, {} not found",
                cleaned.size(), totalIssues, groups.size(), affectedBans.size(), cleanRows, missing.size());

        return new CheckBansResponse(
                cleaned.size(),
                totalIssues,
                affectedBans.size(),
                cleanRows,
                outcome.rows().size(),
                List.copyOf(missing),
                config.banColumn(),
                outcome.columns(),
                List.copyOf(groups),
                outcome.sql(),
                outcome.jobId(),
                outcome.elapsedMs(),
                outcome.truncated(),
                buildMessage(groups, affectedBans.size(), cleanRows, missing));
    }

    private void validate(List<String> bans) {
        if (bans.isEmpty()) {
            throw new ValidationException("Provide at least one BAN in the \"bans\" array.");
        }
        if (bans.size() > config.maxBans()) {
            throw new ValidationException("Too many BANs: " + bans.size() + " were supplied but the limit is "
                    + config.maxBans() + ". Raise query.maxBans if this is intentional.");
        }
        for (String ban : bans) {
            if (ban.length() > 128) {
                throw new ValidationException("BAN '" + ban.substring(0, 32) + "…' is longer than 128 characters.");
            }
        }
    }

    /**
     * Fails loudly, and usefully, when a configured column does not exist in the table. Without
     * this a repointed table would quietly report every row as clean, because a missing column
     * reads as null on both sides of a comparison. The actual column list is included because that
     * is the one thing an operator needs in order to fix it.
     */
    private void assertColumnsPresent(List<String> columns) {
        List<String> absent = evaluator.requiredColumns().stream()
                .filter(required -> !columns.contains(required))
                .toList();
        if (!absent.isEmpty()) {
            throw new ConfigurationException("Column" + (absent.size() == 1 ? " " : "s ")
                    + String.join(", ", absent) + (absent.size() == 1 ? " is" : " are")
                    + " not in " + repository.targetTable()
                    + ". Check the bigquery.banColumn / bigquery.issue.* settings. Available columns: "
                    + String.join(", ", columns));
        }
    }

    private String buildMessage(List<IssueGroup> groups, int affectedBans, int cleanRows, List<String> missing) {
        StringBuilder sb = new StringBuilder();
        if (groups.isEmpty()) {
            sb.append("No discrepancies found.");
            if (cleanRows > 0) {
                sb.append(' ').append(cleanRows).append(cleanRows == 1 ? " row is" : " rows are")
                        .append(" fully reconciled across all three checks.");
            }
        } else {
            sb.append(affectedBans).append(affectedBans == 1 ? " account has " : " accounts have ")
                    .append(groups.size() == 1 ? "1 issue" : groups.size() + " kinds of issue")
                    .append(": ");
            List<String> parts = new ArrayList<>(groups.size());
            for (IssueGroup group : groups) {
                parts.add(group.rowCount() + " x " + group.title());
            }
            sb.append(String.join(", ", parts)).append('.');
            if (cleanRows > 0) {
                sb.append(' ').append(cleanRows).append(" clean row")
                        .append(cleanRows == 1 ? " was" : "s were").append(" filtered out.");
            }
        }
        appendMissing(sb, missing);
        return sb.toString();
    }

    private void appendMissing(StringBuilder sb, List<String> missing) {
        if (missing.isEmpty()) {
            return;
        }
        sb.append(' ').append(missing.size())
                .append(missing.size() == 1 ? " BAN was" : " BANs were")
                .append(" not found in the reconciliation table: ");
        // Keep the message readable when someone pastes a thousand unknown accounts.
        List<String> shown = missing.size() > 10 ? missing.subList(0, 10) : missing;
        sb.append(String.join(", ", shown));
        if (missing.size() > shown.size()) {
            sb.append(" (+").append(missing.size() - shown.size()).append(" more)");
        }
        sb.append('.');
    }

    private static String textOf(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    /** Used by the health endpoint to echo the active rules. */
    @Override
    public String issueRules() {
        return evaluator.describe();
    }
}
