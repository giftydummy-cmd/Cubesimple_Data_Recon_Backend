package com.brightspeed.datarecon.integration;

/**
 * One completed call to the ServiceNow instance, with the parts of its {@code result} envelope
 * that the console shows an operator.
 *
 * <p>The HTTP status alone is not the verdict. The scripted REST API answers
 * {@code 200 {"result":{"status":"failure", ...}}} for a request it accepted but could not carry
 * out, so {@link #successful()} requires both a 2xx <em>and</em> a non-failure body status.
 *
 * @param statusCode  HTTP status the instance returned
 * @param flowStatus  {@code result.status} — "success", "failure", "error", or null when absent
 * @param flowMessage {@code result.message} — e.g. "C360 sync subflow triggered successfully."
 * @param orderId     {@code result.order_id} of the order the sync ran against, when reported
 * @param orderStatus {@code result.order_status}, when reported
 * @param body        raw response body, truncated (never null; may be empty)
 * @param elapsedMs   wall-clock time of the call
 * @param url         the URL that was called, with no credentials in it
 */
public record ServiceNowResponse(
        int statusCode,
        String flowStatus,
        String flowMessage,
        String orderId,
        String orderStatus,
        String body,
        long elapsedMs,
        String url) {

    /** True only when the instance both accepted the request and reported the flow as started. */
    public boolean successful() {
        return statusCode >= 200 && statusCode < 300
                && !"failure".equalsIgnoreCase(flowStatus)
                && !"error".equalsIgnoreCase(flowStatus);
    }

    /**
     * True when the resource ran and found no order for the account.
     *
     * <p>The {@code om_c360_sync} script returns 404 for exactly one reason — its
     * {@code account.sn_tmt_core_external_id} lookup matched no order — and it always attaches its
     * own {@code result.message} when it does. A 404 with <em>no</em> such message did not come
     * from the script at all and means the path is wrong, which is a different problem entirely.
     *
     * <p>Worth separating because retrying is futile here: the account is absent from ServiceNow,
     * so the call will fail identically until the order exists.
     */
    public boolean noOrderFound() {
        return statusCode == 404 && flowMessage != null;
    }
}
