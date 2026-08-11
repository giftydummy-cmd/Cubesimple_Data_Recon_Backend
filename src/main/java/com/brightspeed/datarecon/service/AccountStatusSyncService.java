package com.brightspeed.datarecon.service;

import com.brightspeed.datarecon.dto.ResolveAccountStatusResponse;

import java.util.List;

/**
 * The "Resolve" use-case for an OM vs C360 account-status mismatch: hand the account to
 * ServiceNow, which runs the flow that rewrites the C360 status to match OM.
 */
public interface AccountStatusSyncService {

    /**
     * Confirms each account really is out of sync between OM and C360, then triggers the
     * ServiceNow flow for the ones that are.
     *
     * @param requestedBans accounts to resolve, as typed by the operator
     */
    ResolveAccountStatusResponse resolve(List<String> requestedBans);
}
