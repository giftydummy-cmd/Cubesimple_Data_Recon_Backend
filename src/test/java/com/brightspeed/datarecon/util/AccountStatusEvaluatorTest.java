package com.brightspeed.datarecon.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The OM vs C360 rule that decides whether the ServiceNow sync flow is triggered. Getting this
 * wrong either fires the flow at accounts that are already correct or silently leaves a real
 * mismatch unresolved, so the boundary cases are pinned here.
 */
class AccountStatusEvaluatorTest {

    @Test
    void activeInOmAndInactiveInC360IsTheMismatchTheFlowFixes() {
        assertTrue(AccountStatusEvaluator.isOmC360Mismatch("Active", "Inactive"));
    }

    @Test
    void differentSpellingsOfTheSameStateAreNotAMismatch() {
        // Each system writes the same state its own way; only the canonical bucket matters.
        assertFalse(AccountStatusEvaluator.isOmC360Mismatch("active", "ACTIVE"));
        assertFalse(AccountStatusEvaluator.isOmC360Mismatch("Disconnect All", "Z003-INACVOLNDISCNCT"));
    }

    @Test
    void brimIsIgnored() {
        // A three-way mismatch driven purely by BRIM is not this flow's to resolve.
        assertTrue(AccountStatusEvaluator.isMismatch("Active", "Active", "Suspended"));
        assertFalse(AccountStatusEvaluator.isOmC360Mismatch("Active", "Active"));
    }

    @Test
    void unreadableStatusCountsAsAMismatchRatherThanBeingHidden() {
        assertTrue(AccountStatusEvaluator.isOmC360Mismatch("Active", "something we have never seen"));
        assertTrue(AccountStatusEvaluator.isOmC360Mismatch("Active", null));
        assertTrue(AccountStatusEvaluator.isOmC360Mismatch("Active", "   "));
    }

    @Test
    void twoUnreadableStatusesAgree() {
        // Both UNKNOWN: there is no evidence of a difference, so the flow is not triggered.
        assertFalse(AccountStatusEvaluator.isOmC360Mismatch(null, ""));
    }
}
