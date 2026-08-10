package com.brightspeed.datarecon.service.impl;

import com.brightspeed.datarecon.config.AppConfig;
import com.brightspeed.datarecon.config.AppConfig.BanMatchMode;
import com.brightspeed.datarecon.dto.CheckBansResponse;
import com.brightspeed.datarecon.exception.ConfigurationException;
import com.brightspeed.datarecon.exception.ValidationException;
import com.brightspeed.datarecon.model.QueryOutcome;
import com.brightspeed.datarecon.model.ReconRecord;
import com.brightspeed.datarecon.repository.BigQueryRepository;
import com.brightspeed.datarecon.service.ReconciliationService;
import com.brightspeed.datarecon.util.BanUtil;
import com.brightspeed.datarecon.util.VerdictEvaluator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The reconciliation rule, in one place:
 * <ol>
 *   <li>normalise and validate the requested BANs;</li>
 *   <li>fetch their rows from BigQuery;</li>
 *   <li>classify each row by its Verdict;</li>
 *   <li>return <em>only</em> the discrepancies.</li>
 * </ol>
 * Healthy rows are counted and dropped inside this method — they never reach the controller, so
 * there is no path by which a 100% account can appear in the UI.
 */
@Service
public class ReconciliationServiceImpl implements ReconciliationService {

    private static final Logger log = LoggerFactory.getLogger(ReconciliationServiceImpl.class);

    private final BigQueryRepository repository;
    private final AppConfig config;
    private final VerdictEvaluator verdictEvaluator;

    public ReconciliationServiceImpl(BigQueryRepository repository, AppConfig config) {
        this.repository = repository;
        this.config = config;
        this.verdictEvaluator = new VerdictEvaluator(config);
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

        List<ReconRecord> classified = classify(outcome);

        List<Map<String, Object>> discrepancies = new ArrayList<>();
        int healthyCount = 0;
        Set<String> foundBans = new HashSet<>();

        for (ReconRecord record : classified) {
            foundBans.add(BanUtil.normalize(record.ban()));
            if (record.healthy()) {
                healthyCount++;          // counted, then deliberately discarded
            } else {
                discrepancies.add(record.fields());
            }
        }

        List<String> missing = new ArrayList<>();
        for (String ban : cleaned) {
            if (!foundBans.contains(BanUtil.normalize(ban))) {
                missing.add(ban);
            }
        }

        log.info("Checked {} BAN(s): {} discrepancy row(s), {} healthy row(s) suppressed, {} not found",
                cleaned.size(), discrepancies.size(), healthyCount, missing.size());

        return new CheckBansResponse(
                cleaned.size(),
                discrepancies.size(),
                healthyCount,
                outcome.rows().size(),
                List.copyOf(missing),
                config.banColumn(),
                config.verdictColumn(),
                outcome.columns(),
                List.copyOf(discrepancies),
                outcome.sql(),
                outcome.jobId(),
                outcome.elapsedMs(),
                outcome.truncated(),
                buildMessage(discrepancies.size(), healthyCount, missing));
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
     * Fails loudly, and usefully, when the configured column names do not exist in the table. The
     * actual column list is included because that is the one thing an operator needs to fix it.
     */
    private void assertColumnsPresent(List<String> columns) {
        if (!columns.contains(config.banColumn())) {
            throw new ConfigurationException("Column '" + config.banColumn()
                    + "' (bigquery.banColumn) is not in " + repository.targetTable()
                    + ". Available columns: " + String.join(", ", columns));
        }
        if (!columns.contains(config.verdictColumn())) {
            throw new ConfigurationException("Column '" + config.verdictColumn()
                    + "' (bigquery.verdictColumn) is not in " + repository.targetTable()
                    + ". Available columns: " + String.join(", ", columns));
        }
    }

    private List<ReconRecord> classify(QueryOutcome outcome) {
        List<ReconRecord> records = new ArrayList<>(outcome.rows().size());
        for (Map<String, Object> row : outcome.rows()) {
            Object banValue = row.get(config.banColumn());
            Object verdictValue = row.get(config.verdictColumn());
            records.add(new ReconRecord(
                    banValue == null ? "" : String.valueOf(banValue),
                    verdictValue == null ? null : String.valueOf(verdictValue),
                    verdictEvaluator.isHealthy(verdictValue),
                    row));
        }
        return records;
    }

    private String buildMessage(int discrepancies, int healthy, List<String> missing) {
        if (discrepancies == 0) {
            StringBuilder sb = new StringBuilder("No discrepancies found.");
            if (healthy > 0) {
                sb.append(' ').append(healthy)
                        .append(healthy == 1 ? " account is" : " accounts are")
                        .append(" fully reconciled (Verdict ").append(config.healthyVerdict()).append(").");
            }
            appendMissing(sb, missing);
            return sb.toString();
        }

        StringBuilder sb = new StringBuilder();
        sb.append(discrepancies).append(discrepancies == 1 ? " discrepancy" : " discrepancies").append(" found.");
        if (healthy > 0) {
            sb.append(' ').append(healthy).append(" healthy row")
                    .append(healthy == 1 ? " was" : "s were").append(" filtered out.");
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
                .append(" not present in ").append(repository.targetTable()).append(": ");
        // Keep the message readable when someone pastes a thousand unknown accounts.
        List<String> shown = missing.size() > 10 ? missing.subList(0, 10) : missing;
        sb.append(String.join(", ", shown));
        if (missing.size() > shown.size()) {
            sb.append(" (+").append(missing.size() - shown.size()).append(" more)");
        }
        sb.append('.');
    }

    /** Used by the health endpoint to echo the active rule. */
    @Override
    public String verdictRule() {
        return verdictEvaluator.describe();
    }
}
