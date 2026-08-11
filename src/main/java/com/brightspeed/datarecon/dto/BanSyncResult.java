package com.brightspeed.datarecon.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * What happened to one account in a {@code /api/resolve-account-status} call.
 *
 * <p>The list holds one of these per requested BAN, in request order, so the console can update
 * exactly the row the operator clicked even when a batch partially fails.
 *
 * @param ban               the account, as it was requested
 * @param status            {@link #TRIGGERED}, {@link #SKIPPED} or {@link #FAILED}
 * @param reason            machine-readable "why", set on a skip: {@link #ALREADY_IN_SYNC} or
 *                          {@link #NOT_IN_STATUS_TABLE}. The two are very different findings and
 *                          must not be summarised as one.
 * @param message           the sentence to show the operator, e.g. "Flow triggered"
 * @param omStatus          OM's account status at the moment of the check, when it was read
 * @param c360Status        C360's account status at the moment of the check, when it was read
 * @param serviceNowMessage ServiceNow's own wording, e.g. "C360 sync subflow triggered successfully."
 * @param orderId           the order the sync ran against, when ServiceNow reported one
 * @param orderStatus       that order's status, when ServiceNow reported one
 * @param httpStatus        status ServiceNow returned, absent when it was never called
 * @param elapsedMs         duration of the ServiceNow call, absent when it was never called
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record BanSyncResult(
        String ban,
        String status,
        String reason,
        String message,
        String omStatus,
        String c360Status,
        String serviceNowMessage,
        String orderId,
        String orderStatus,
        Integer httpStatus,
        Long elapsedMs) {

    /** ServiceNow accepted the call and the sync flow is running. */
    public static final String TRIGGERED = "TRIGGERED";
    /** Nothing to do; {@code reason} says which kind of nothing. */
    public static final String SKIPPED = "SKIPPED";
    /** The flow could not be started; {@code message} says why. */
    public static final String FAILED = "FAILED";

    /** Skip reason: OM and C360 already resolve to the same status, so the flow would be a no-op. */
    public static final String ALREADY_IN_SYNC = "ALREADY_IN_SYNC";
    /** Skip reason: the account has no row in the account-status table, so no mismatch is known. */
    public static final String NOT_IN_STATUS_TABLE = "NOT_IN_STATUS_TABLE";
    /**
     * Failure reason: ServiceNow has no order for this account, so there is nothing to sync from.
     * Separated from a plain failure because retrying cannot change it — the order has to exist
     * in ServiceNow first.
     */
    public static final String NO_ORDER_IN_SERVICENOW = "NO_ORDER_IN_SERVICENOW";

    /**
     * "Flow triggered" is fixed wording the console keys on; ServiceNow's own sentence rides
     * alongside it in {@code serviceNowMessage} rather than replacing it.
     */
    public static BanSyncResult triggered(String ban, String om, String c360,
                                          String serviceNowMessage, String orderId, String orderStatus,
                                          int httpStatus, long elapsedMs) {
        return new BanSyncResult(ban, TRIGGERED, null, "Flow triggered", om, c360,
                serviceNowMessage, orderId, orderStatus, httpStatus, elapsedMs);
    }

    public static BanSyncResult alreadyInSync(String ban, String om, String c360) {
        return new BanSyncResult(ban, SKIPPED, ALREADY_IN_SYNC,
                "OM and C360 already agree for BAN " + ban + " (both " + om + "), so no sync was needed.",
                om, c360, null, null, null, null, null);
    }

    public static BanSyncResult notInStatusTable(String ban) {
        return new BanSyncResult(ban, SKIPPED, NOT_IN_STATUS_TABLE,
                "BAN " + ban + " is not in the account status table, so there is no OM/C360 mismatch "
                        + "to resolve.",
                null, null, null, null, null, null, null);
    }

    public static BanSyncResult failed(String ban, String message, String om, String c360, Integer httpStatus) {
        return new BanSyncResult(ban, FAILED, null, message, om, c360, null, null, null, httpStatus, null);
    }

    /** Still a failure — the mismatch is unresolved — but one no amount of retrying will fix. */
    public static BanSyncResult noOrder(String ban, String message, String om, String c360) {
        return new BanSyncResult(ban, FAILED, NO_ORDER_IN_SERVICENOW, message, om, c360,
                null, null, null, 404, null);
    }
}
