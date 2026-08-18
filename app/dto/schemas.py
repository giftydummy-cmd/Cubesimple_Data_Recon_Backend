"""Request and response bodies of the HTTP API.

Field names are snake_case in Python but serialise as camelCase, which is the contract the frontend
was written against and which the Spring Boot backend produced. ``populate_by_name`` means either
spelling is accepted on the way in.
"""

from __future__ import annotations

from typing import Any, Dict, List, Optional

from pydantic import BaseModel, ConfigDict
from pydantic.alias_generators import to_camel


class CamelModel(BaseModel):
    model_config = ConfigDict(alias_generator=to_camel, populate_by_name=True)


class CheckBansRequest(BaseModel):
    """Body of ``POST /api/check-bans``::

        { "bans": ["BAN001", "BAN002", "BAN003"] }
    """

    model_config = ConfigDict(extra="ignore")

    #: Accounts to check. Blanks and duplicates are removed server-side.
    bans: Optional[List[Optional[str]]] = None


class AccountStatusResult(CamelModel):
    """The OM vs C360 account-status section of a ``/check-bans`` response.

    ``data`` holds only the accounts whose status differs between OM and C360, as the source rows
    verbatim (keys are the real BigQuery column names, ordered as ``columns``). Accounts whose
    statuses agree are never included.

    This is the one issue the console can actually repair, so it carries ``resolvable`` — see
    :class:`IssueGroup` for why the other three do not.
    """

    #: Stable identifier, matching the shape of an :class:`IssueGroup`.
    code: str = "ACCOUNT_STATUS_MISMATCH"
    #: Heading for the card.
    title: str = "Account status mismatch — OM vs C360"
    #: One sentence explaining what the finding means.
    summary: str = "OM and C360 disagree on the account's status."
    #: The rule in terms of the real column names.
    rule: str
    #: ``High`` or ``Medium``.
    severity: str = "High"
    #: True when Resolve can be clicked, i.e. ServiceNow is reachable and configured.
    resolvable: bool = False
    #: Why Resolve is unavailable; null when it is available.
    resolve_hint: Optional[str] = None
    #: Number of accounts with a status mismatch (size of ``data``).
    mismatches: int
    #: Which key in ``data`` holds the BAN.
    ban_column: str
    #: Column names of the account-status table, in schema order.
    columns: List[str]
    #: One row per mismatched account.
    data: List[Dict[str, Any]]
    #: Human-readable summary, e.g. "2 accounts have an account status mismatch...".
    message: str


class IssueGroup(CamelModel):
    """One issue section of a ``/check-bans`` response: every row that raised this particular
    discrepancy, plus the metadata the console renders the section header from.

    A row that raises two issues appears in two groups. That is deliberate — the operator is
    looking at "which accounts have this problem", and an account with two problems has to show up
    under both.

    ``data`` holds the source rows: keys are the real BigQuery column names, so the frontend needs
    no schema knowledge. The one added key is ``_issues``, the codes of every issue that row
    raised — that is how a row listed here can also say "and it has these other problems too".
    ``columns`` is the compact subset worth showing by default; the full list lives at the top
    level of the response.
    """

    #: Stable identifier, e.g. ``FEATURE_CODE_MISMATCH``.
    code: str
    #: Heading for the card, e.g. "Feature code mismatch".
    title: str
    #: One sentence explaining what the finding means.
    summary: str
    #: The rule in terms of the real column names, e.g. ``OM_Feature_Code != BRIM_Feature_Code``.
    rule: str
    #: ``High`` or ``Medium``.
    severity: str
    #: Compact column subset for this issue, in schema order.
    columns: List[str]
    #: Rows in ``data``.
    row_count: int
    #: Distinct BANs across those rows — an account with ten bad features counts once.
    ban_count: int
    #: One entry per offending row.
    data: List[Dict[str, Any]]
    #: Always false: no write-back exists for the product/feature issues, so the console must not
    #: offer a Resolve button that would silently do nothing.
    resolvable: bool = False
    #: Why Resolve is unavailable, shown as the disabled button's tooltip.
    resolve_hint: Optional[str] = (
        "No write-back exists for this issue yet — only the OM vs C360 account status mismatch "
        "can be resolved from here.")


class CheckBansResponse(CamelModel):
    """Body of a successful ``POST /api/check-bans``.

    ``issues`` carries one section per discrepancy type, holding only the rows that raised it. Rows
    where all three rules pass are counted in ``cleanRows`` and are never serialised, so a fully
    reconciled account cannot leak into the UI.

    Because the backend is schema-agnostic, each row inside a group is the source row verbatim:
    keys are the real BigQuery column names, ordered as ``columns``. ``banColumn`` tells the
    frontend which of those keys holds the account number.
    """

    #: Unique BANs the caller asked about.
    total_scanned: int
    #: Issue rows summed across every group; a row raising two issues counts twice.
    total_issues: int
    #: Distinct BANs with at least one issue.
    affected_bans: int
    #: Rows suppressed because all three rules passed.
    clean_rows: int
    #: Rows BigQuery actually matched (a BAN can have many product/feature rows).
    rows_returned: int
    #: Requested BANs with no row in the table at all.
    missing_bans: List[str]
    #: Which key in each row holds the BAN.
    ban_column: str
    #: Every column of the table, in schema order, for the "show all" view.
    columns: List[str]
    #: One section per issue type; types with no findings are omitted.
    issues: List[IssueGroup]
    #: The exact SQL that was submitted (parameters are shown as ``@bans``).
    sql: str
    #: BigQuery job id, for cross-referencing in the Cloud console.
    job_id: str
    elapsed_ms: int
    #: True when more rows existed than ``query.maxRows`` allowed us to read.
    truncated: bool
    #: Human-readable summary; "No discrepancies found." when nothing was raised.
    message: str
    #: OM vs C360 vs BRIM account-status mismatches for the same BANs; null when the check is off.
    account_status: Optional[AccountStatusResult] = None


class ResolveRequest(BaseModel):
    """Body of ``POST /api/resolve``::

        { "bans": ["300814193", "501611807"] }

    Only the OM vs C360 account-status issue can be resolved, so no issue code is needed.
    """

    model_config = ConfigDict(extra="ignore")

    #: Accounts to push from OM into C360. Blanks and duplicates are removed server-side.
    bans: Optional[List[Optional[str]]] = None


class ResolveResult(CamelModel):
    """What happened to one account."""

    ban: str
    ok: bool
    #: ServiceNow's HTTP status, or null when the request never got a response.
    status: Optional[int] = None
    #: Written for the operator: what happened, and what to do about it if it failed.
    message: str


class ResolveResponse(CamelModel):
    """Body of ``POST /api/resolve``.

    Partial success is normal — one account can sync while another 404s — so the per-account
    outcome is always returned and the caller decides how to present it.
    """

    requested: int
    resolved: int
    failed: int
    results: List[ResolveResult]
    message: str


class ErrorResponse(BaseModel):
    """Uniform error body. The frontend reads ``error`` directly, so the text is written for a
    human operator rather than for a log parser."""

    #: The message to show.
    error: str
    #: Stable machine-readable code (INVALID_REQUEST, BIGQUERY_ERROR, ...).
    code: str
    #: Optional extra context, e.g. the underlying BigQuery reason.
    detail: Optional[str] = None
