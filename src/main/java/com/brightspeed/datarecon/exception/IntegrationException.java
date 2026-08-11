package com.brightspeed.datarecon.exception;

/**
 * A downstream system (today: ServiceNow) refused the call, failed, or timed out.
 *
 * <p>Maps to HTTP 502 — the request was well-formed and this backend worked; something it depends
 * on did not. {@link #SERVICE_UNAVAILABLE} is the one exception: 503 for "the integration is not
 * configured on this deployment", which is an operator action rather than a downstream fault.
 */
public class IntegrationException extends ApiException {

    public IntegrationException(String message) {
        super(502, "SERVICENOW_ERROR", message);
    }

    public IntegrationException(String message, Throwable cause) {
        super(502, "SERVICENOW_ERROR", message, cause);
    }

    private IntegrationException(int status, String code, String message) {
        super(status, code, message);
    }

    /** The endpoint exists but this deployment has no ServiceNow instance wired up. */
    public static IntegrationException notConfigured(String message) {
        return new IntegrationException(503, "SERVICENOW_NOT_CONFIGURED", message);
    }
}
