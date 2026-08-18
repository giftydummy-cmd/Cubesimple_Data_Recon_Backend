"""Decides whether OM and C360 agree on an account's status.

Each system spells the same state differently -- OM says ``inactive``, C360 says ``Inactive``, BRIM
says ``Z003-INACVOLNDISCNCT`` -- so raw string comparison is useless. Every raw value is first
normalised into a canonical bucket, and the account is a mismatch when the two buckets differ.

Only OM and C360 are compared, because that pair is the one the ServiceNow ``om_c360_sync``
write-back can actually repair: resolving an account pushes OM's status into C360. BRIM's status is
still returned with the row for context, it just does not decide whether the row is reported.

Deliberately conservative, like :mod:`app.util.issue_evaluator`: a value we cannot interpret
becomes ``UNKNOWN``, which never equals a known bucket, so an unrecognised status shows up as a
mismatch instead of being silently hidden.
"""

from __future__ import annotations

import re
from typing import Any, Dict

#: Raw status (upper-cased, whitespace-collapsed, underscores as spaces) to canonical bucket.
BUCKETS: Dict[str, str] = {
    # active
    "ACTIVE": "ACTIVE",
    "RESTORE ALL": "ACTIVE",
    # inactive / disconnected
    "INACTIVE": "INACTIVE",
    "Z003-INACVOLNDISCNCT": "INACTIVE",
    "DISCONNECT ALL": "INACTIVE",
    "DISCONNECT NON ES": "INACTIVE",
    "DISCONNECCT NON ES": "INACTIVE",   # typo as it appears in the data
    "NPDC-NOPAYPOSTPAIDDC": "INACTIVE",
    # payment trouble
    "JEOPARDY": "JEOPARDY",
    "PAYMENT PAST DUE": "JEOPARDY",
    # lifecycle
    "PENDING": "PENDING",
    "PENDING DISCONNECT": "PENDING_DISCONNECT",
    "PAUSED": "PAUSED",
    "CANCELLED": "CANCELLED",
    # suspended
    "SUSPENDED": "SUSPENDED",
    "SUSPEND ALL": "SUSPENDED",
    "SUSPEND NON ES": "SUSPENDED",
    "SUSPEND ALL DISCONNECT NON ES": "SUSPENDED",
    "RESTORE ES SUSPEND NON ES": "SUSPENDED",
    # the account is not known to that system at all
    "NOT IN C360": "NOT_PRESENT",
    "NOT IN BRIM": "NOT_PRESENT",
    "NOT IN OM": "NOT_PRESENT",
}

_WHITESPACE = re.compile(r"\s+")


def normalize(raw_status: Any) -> str:
    """Canonical bucket for a raw status value; ``UNKNOWN`` when None, blank or unrecognised."""
    if raw_status is None:
        return "UNKNOWN"
    cleaned = _WHITESPACE.sub(" ", str(raw_status).strip().upper().replace("_", " "))
    if not cleaned:
        return "UNKNOWN"
    return BUCKETS.get(cleaned, "UNKNOWN")


def is_mismatch(om_status: Any, c360_status: Any) -> bool:
    """True when OM and C360 do not resolve to the same canonical bucket."""
    return normalize(om_status) != normalize(c360_status)


def is_c360_behind_om(om_status: Any, c360_status: Any) -> bool:
    """True for the case ``om_c360_sync`` is built to fix: OM active, C360 not.

    Any OM/C360 disagreement is reported, but this is the one the write-back demonstrably repairs,
    so it is called out separately rather than being assumed of every mismatch.
    """
    return normalize(om_status) == "ACTIVE" and normalize(c360_status) != "ACTIVE"
