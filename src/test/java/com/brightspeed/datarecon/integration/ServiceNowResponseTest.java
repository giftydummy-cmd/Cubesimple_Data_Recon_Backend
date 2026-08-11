package com.brightspeed.datarecon.integration;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * How a ServiceNow reply is judged. Both rules here exist because the obvious reading of the
 * response is wrong: a 2xx does not mean the flow started, and a 404 does not mean the path is
 * broken.
 */
class ServiceNowResponseTest {

    private static ServiceNowResponse reply(int status, String flowStatus, String flowMessage) {
        return new ServiceNowResponse(status, flowStatus, flowMessage, null, null, "{}", 10, "http://x/y");
    }

    @Test
    void successNeedsBothA2xxAndANonFailureBody() {
        assertTrue(reply(200, "success", "C360 sync subflow triggered successfully.").successful());
    }

    @Test
    void a2xxThatReportsFailureInTheBodyIsNotSuccess() {
        // The scripted REST API answers 200 with a failure envelope; trusting the HTTP code alone
        // would tell the operator "Flow triggered" for a sync that never ran.
        assertFalse(reply(200, "failure", "Invalid content-type.").successful());
        assertFalse(reply(200, "error", "Failed to trigger subflow: ...").successful());
    }

    @Test
    void aBodylessSuccessIsStillASuccess() {
        assertTrue(reply(201, null, null).successful());
    }

    @Test
    void a404FromTheScriptMeansTheAccountHasNoOrder() {
        ServiceNowResponse r = reply(404, "error", "No order found for BAN: 313611149");
        assertTrue(r.noOrderFound());
        assertFalse(r.successful());
    }

    @Test
    void a404WithNoScriptMessageIsAWiringProblemNotAMissingOrder() {
        // Nothing answered from the resource itself, so the path is wrong — a different fix.
        assertFalse(reply(404, null, null).noOrderFound());
    }

    @Test
    void otherFailuresAreNotMistakenForAMissingOrder() {
        assertFalse(reply(401, "failure", "User Not Authenticated").noOrderFound());
        assertFalse(reply(500, "error", "Failed to trigger subflow").noOrderFound());
    }
}
