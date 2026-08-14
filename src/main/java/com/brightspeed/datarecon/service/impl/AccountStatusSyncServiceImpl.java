package com.brightspeed.datarecon.service.impl;

import com.brightspeed.datarecon.config.AppConfig;
import com.brightspeed.datarecon.config.AppConfig.BanMatchMode;
import com.brightspeed.datarecon.dto.BanSyncResult;
import com.brightspeed.datarecon.dto.ResolveAccountStatusResponse;
import com.brightspeed.datarecon.exception.ApiException;
import com.brightspeed.datarecon.exception.IntegrationException;
import com.brightspeed.datarecon.exception.ValidationException;
import com.brightspeed.datarecon.integration.ServiceNowClient;
import com.brightspeed.datarecon.integration.ServiceNowResponse;
import com.brightspeed.datarecon.model.QueryOutcome;
import com.brightspeed.datarecon.repository.BigQueryRepository;
import com.brightspeed.datarecon.service.AccountStatusSyncService;
import com.brightspeed.datarecon.util.AccountStatusEvaluator;
import com.brightspeed.datarecon.util.BanUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Resolving an OM vs C360 mismatch, in order:
 * <ol>
 *   <li>normalise and validate the requested BANs;</li>
 *   <li>re-read their current OM and C360 statuses from BigQuery;</li>
 *   <li>trigger the ServiceNow sync flow for the accounts that genuinely disagree;</li>
 *   <li>report per-BAN what happened.</li>
 * </ol>
 *
 * <p>Step 2 is what keeps a double-click, a stale browser tab, or a "Resolve all" over a list that
 * has moved on from firing flows against accounts that are already correct. It re-reads rather
 * than trusting the row the console posted back, because the console's copy is as old as the last
 * {@code /check-bans}.
 *
 * <p>One failing account never aborts the others: each is attempted independently and the
 * outcomes are collected, so a batch of ten with one bad BAN still syncs the other nine.
 */
@Service
public class AccountStatusSyncServiceImpl implements AccountStatusSyncService {

    private static final Logger log = LoggerFactory.getLogger(AccountStatusSyncServiceImpl.class);

    private final BigQueryRepository repository;
    private final ServiceNowClient serviceNow;
    private final AppConfig config;

    public AccountStatusSyncServiceImpl(BigQueryRepository repository, ServiceNowClient serviceNow,
                                        AppConfig config) {
        this.repository = repository;
        this.serviceNow = serviceNow;
        this.config = config;
    }

    @Override
    public ResolveAccountStatusResponse resolve(List<String> requestedBans) {
        List<String> cleaned = BanUtil.clean(requestedBans);
        validate(cleaned);

        // Fail before any flow is triggered, not halfway through the list.
        if (!serviceNow.available()) {
            throw IntegrationException.notConfigured(
                    "ServiceNow is not configured on this backend, so the OM to C360 sync cannot be "
                            + "triggered. Set servicenow.baseUrl, servicenow.username and "
                            + "servicenow.password in application.properties, then restart.");
        }

        Map<String, Map<String, Object>> currentStatus = loadCurrentStatus(cleaned);

        List<BanSyncResult> results = new ArrayList<>(cleaned.size());
        for (String ban : cleaned) {
            results.add(syncOne(ban, currentStatus.get(BanUtil.normalize(ban))));
        }

        int triggered = count(results, BanSyncResult.TRIGGERED);
        int skipped = count(results, BanSyncResult.SKIPPED);
        int failed = count(results, BanSyncResult.FAILED);

        log.info("Resolve account status for {} BAN(s): {} triggered, {} skipped, {} failed",
                cleaned.size(), triggered, skipped, failed);

        return new ResolveAccountStatusResponse(
                cleaned.size(), triggered, skipped, failed, List.copyOf(results),
                buildMessage(triggered, skipped, failed, results));
    }

    /**
     * One account: check it is really out of sync, then hand it to ServiceNow.
     *
     * @param row the account's current status row, or null when the table has no such account
     */
    private BanSyncResult syncOne(String ban, Map<String, Object> row) {
        String om = null;
        String c360 = null;

        if (config.serviceNowVerifyBeforeSync() && config.accountStatusCheckEnabled()) {
            if (row == null) {
                return BanSyncResult.notInStatusTable(ban);
            }
            om = valueOf(row.get(config.accountStatusOmColumn()));
            c360 = valueOf(row.get(config.accountStatusC360Column()));

            if (!AccountStatusEvaluator.isOmC360Mismatch(
                    row.get(config.accountStatusOmColumn()),
                    row.get(config.accountStatusC360Column()))) {
                return BanSyncResult.alreadyInSync(ban, om, c360);
            }
        }

        try {
            ServiceNowResponse response = serviceNow.triggerOmC360Sync(ban);
            if (response.successful()) {
                return BanSyncResult.triggered(ban, om, c360,
                        response.flowMessage(), response.orderId(), response.orderStatus(),
                        response.statusCode(), response.elapsedMs());
            }
            if (response.noOrderFound()) {
                return BanSyncResult.noOrder(ban, serviceNow.explain(response), om, c360);
            }
            return BanSyncResult.failed(ban, serviceNow.explain(response), om, c360, response.statusCode());

        } catch (ApiException e) {
            // Already carries an operator-facing sentence; keep it and move to the next account.
            log.warn("ServiceNow sync failed for BAN {}: {}", ban, e.getMessage());
            return BanSyncResult.failed(ban, e.getMessage(), om, c360, null);
        } catch (RuntimeException e) {
            log.error("Unexpected failure syncing BAN {}", ban, e);
            return BanSyncResult.failed(ban,
                    "Unexpected failure while triggering the sync for BAN " + ban + ": " + e.getMessage(),
                    om, c360, null);
        }
    }

    /**
     * Current OM/C360 statuses for the requested accounts, keyed by normalised BAN.
     *
     * <p>Returns an empty map when verification is switched off or the status table is not
     * configured — {@link #syncOne} then skips the check and triggers directly.
     */
    private Map<String, Map<String, Object>> loadCurrentStatus(List<String> cleaned) {
        if (!config.serviceNowVerifyBeforeSync() || !config.accountStatusCheckEnabled()) {
            log.warn("Triggering the ServiceNow sync without re-checking OM/C360 "
                    + "(servicenow.verifyBeforeSync={}, account status check enabled={})",
                    config.serviceNowVerifyBeforeSync(), config.accountStatusCheckEnabled());
            return Map.of();
        }

        List<String> queryBans = config.banMatchMode() == BanMatchMode.NORMALIZED
                ? BanUtil.normalizeAll(cleaned)
                : cleaned;

        QueryOutcome outcome = repository.fetchAccountStatusByBans(queryBans);

        Map<String, Map<String, Object>> byBan = new LinkedHashMap<>();
        for (Map<String, Object> row : outcome.rows()) {
            byBan.put(BanUtil.normalize(valueOf(row.get(config.accountStatusBanColumn()))), row);
        }
        return byBan;
    }

    private void validate(List<String> bans) {
        if (bans.isEmpty()) {
            throw new ValidationException("Provide at least one BAN in the \"bans\" array.");
        }
        if (bans.size() > config.maxBans()) {
            throw new ValidationException("Too many BANs: " + bans.size() + " were supplied but the limit is "
                    + config.maxBans() + ". Raise query.maxBans if this is intentional.");
        }
    }

    private static String valueOf(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static int count(List<BanSyncResult> results, String status) {
        return (int) results.stream().filter(r -> status.equals(r.status())).count();
    }

    private static int countReason(List<BanSyncResult> results, String reason) {
        return (int) results.stream().filter(r -> reason.equals(r.reason())).count();
    }

    /**
     * The sentence the console shows. "Flow triggered" is the wording operators are told to look
     * for, so it leads whenever anything was actually started.
     *
     * <p>The two skip reasons are reported separately on purpose: "already in sync" means the
     * account is fine, while "not in the status table" means the account was never assessed. Rolling
     * both into one count would tell an operator their BAN is healthy when it was simply unknown.
     */
    private static String buildMessage(int triggered, int skipped, int failed, List<BanSyncResult> results) {
        int inSync = countReason(results, BanSyncResult.ALREADY_IN_SYNC);
        int unknown = countReason(results, BanSyncResult.NOT_IN_STATUS_TABLE);
        StringBuilder sb = new StringBuilder();

        if (triggered > 0) {
            sb.append("Flow triggered for ").append(triggered)
                    .append(triggered == 1 ? " BAN" : " BANs")
                    .append(". C360 will be updated to match OM.");
        } else if (failed == 0 && skipped > 0) {
            // Nothing to do is a success, not a silent no-op.
            sb.append("No sync was needed.");
        } else {
            sb.append("No sync flow was triggered.");
        }

        if (inSync > 0) {
            sb.append(' ').append(inSync).append(inSync == 1 ? " BAN is" : " BANs are")
                    .append(" already in sync between OM and C360.");
        }
        if (unknown > 0) {
            sb.append(' ').append(unknown).append(unknown == 1 ? " BAN is" : " BANs are")
                    .append(" not in the account status table, so no mismatch is known for ")
                    .append(unknown == 1 ? "it" : "them").append('.');
        }
        // "No order in ServiceNow" is the common case on this data set and is not an incident, so
        // it gets its own plain sentence instead of being listed among genuine failures.
        int noOrder = countReason(results, BanSyncResult.NO_ORDER_IN_SERVICENOW);
        if (noOrder > 0) {
            sb.append(' ').append(noOrder).append(noOrder == 1 ? " BAN has" : " BANs have")
                    .append(" no order in ServiceNow, so there is nothing for the sync flow to run "
                            + "against. Retrying will not change this.");
        }

        int hardFailures = failed - noOrder;
        if (hardFailures > 0) {
            sb.append(' ').append(hardFailures).append(hardFailures == 1 ? " BAN" : " BANs").append(" failed: ");
            List<String> reasons = results.stream()
                    .filter(r -> BanSyncResult.FAILED.equals(r.status())
                            && !BanSyncResult.NO_ORDER_IN_SERVICENOW.equals(r.reason()))
                    .map(r -> r.ban() + " - " + r.message())
                    .limit(3)
                    .toList();
            sb.append(String.join("; ", reasons));
            if (hardFailures > reasons.size()) {
                sb.append(" (+").append(hardFailures - reasons.size()).append(" more)");
            }
            sb.append('.');
        }
        return sb.toString();
    }
}
