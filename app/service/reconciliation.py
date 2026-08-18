"""The reconciliation rule, in one place:

1. normalise and validate the requested BANs;
2. fetch their rows from the single issue table;
3. run all three rules over every row;
4. return *only* the rows that raised at least one, grouped by issue.

Clean rows are counted and dropped inside :meth:`ReconciliationService.check` — they never reach
the controller, so there is no path by which a fully reconciled row can appear in the UI. A row
raising two issues is emitted under both groups, because the operator works one issue at a time.

All three rules are evaluated here rather than pushed into the WHERE clause. The rules are then
defined exactly once (:mod:`app.util.issue_evaluator`), and the same result set still yields honest
"clean rows" and "BAN not in the table" counts — both of which a filtering query would destroy.
"""

from __future__ import annotations

import logging
from dataclasses import dataclass
from typing import Any, Dict, List, Optional, Sequence, Set

from app.config.app_config import AppConfig, BanMatchMode
from app.dto.schemas import (AccountStatusResult, CheckBansResponse, IssueGroup, ResolveResponse,
                             ResolveResult)
from app.exception.errors import ConfigurationException, ValidationException
from app.integration.servicenow import ServiceNowClient
from app.model.issue_type import IssueType
from app.repository.bigquery_repository import BigQueryRepository
from app.util import account_status_evaluator, ban_util
from app.util.issue_evaluator import IssueEvaluator

log = logging.getLogger(__name__)

#: Key added to every returned row listing all the issue codes that row raised. Underscored so it
#: cannot collide with a BigQuery column name, and absent from ``columns``, so it never appears as
#: a column in the UI's table — it is there so a row shown under one issue can say that it also has
#: the other two.
ISSUE_CODES_KEY = "_issues"


@dataclass(frozen=True)
class _AccountStatusCheck:
    """Everything the account-status query taught us: the API section plus which BANs it found."""

    result: Optional[AccountStatusResult]
    found_bans: Set[str]


class ReconciliationService:
    """The reconciliation use-case exposed to the web layer: check a list of BANs against BigQuery
    and return only the discrepancies, grouped by issue."""

    def __init__(self, repository: BigQueryRepository, config: AppConfig,
                 servicenow: Optional[ServiceNowClient] = None) -> None:
        self._repository = repository
        self._config = config
        self._evaluator = IssueEvaluator(config)
        self._servicenow = servicenow

    def check(self, requested_bans: Optional[Sequence[Optional[str]]]) -> CheckBansResponse:
        cleaned = ban_util.clean(requested_bans)
        self._validate(cleaned)

        # The repository compares against the same form we send, so both sides must agree.
        query_bans = (ban_util.normalize_all(cleaned)
                      if self._config.ban_match_mode is BanMatchMode.NORMALIZED
                      else cleaned)

        outcome = self._repository.fetch_by_bans(query_bans)
        self._assert_columns_present(outcome.columns)

        # Insertion order is the enum's declaration order, so the console always lists the three
        # issues in the same sequence no matter which of them the data happens to raise.
        rows_by_issue: Dict[IssueType, List[Dict[str, Any]]] = {t: [] for t in IssueType}
        bans_by_issue: Dict[IssueType, Set[str]] = {t: set() for t in IssueType}

        found_bans: Set[str] = set()
        affected_bans: Set[str] = set()
        clean_rows = 0

        for row in outcome.rows:
            ban_value = row.get(self._config.ban_column)
            ban = ban_util.normalize("" if ban_value is None else str(ban_value))
            found_bans.add(ban)

            issues = self._evaluator.evaluate(row)
            if not issues:
                clean_rows += 1          # counted, then deliberately discarded
                continue
            affected_bans.add(ban)

            # One enriched copy shared by every group this row lands in, so the row carries its
            # full set of findings wherever it is shown. The source row is left untouched.
            enriched = dict(row)
            enriched[ISSUE_CODES_KEY] = [issue.code for issue in issues]

            for issue in issues:
                rows_by_issue[issue].append(enriched)
                bans_by_issue[issue].add(ban)

        groups: List[IssueGroup] = []
        total_issues = 0
        for issue in IssueType:
            rows = rows_by_issue[issue]
            if not rows:
                continue                 # an issue nobody has is not a section worth rendering
            total_issues += len(rows)
            groups.append(IssueGroup(
                code=issue.code,
                title=issue.title,
                summary=issue.summary,
                rule=self._evaluator.rule_for(issue),
                severity=issue.severity,
                columns=self._evaluator.compact_columns_for(issue, outcome.columns),
                row_count=len(rows),
                ban_count=len(bans_by_issue[issue]),
                data=rows))

        # The status table is queried before computing "missing": a BAN that only exists there
        # (an account with a status mismatch but no product rows) is found, not missing.
        acct_check = self._check_account_status(query_bans)

        missing = [ban for ban in cleaned
                   if ban_util.normalize(ban) not in found_bans
                   and ban_util.normalize(ban) not in acct_check.found_bans]

        log.info("Checked %d BAN(s): %d issue row(s) across %d group(s), %d BAN(s) affected, "
                 "%d clean row(s) suppressed, %d not found",
                 len(cleaned), total_issues, len(groups), len(affected_bans), clean_rows,
                 len(missing))

        return CheckBansResponse(
            total_scanned=len(cleaned),
            total_issues=total_issues,
            affected_bans=len(affected_bans),
            clean_rows=clean_rows,
            rows_returned=len(outcome.rows),
            missing_bans=missing,
            ban_column=self._config.ban_column,
            columns=outcome.columns,
            issues=groups,
            sql=outcome.sql,
            job_id=outcome.job_id,
            elapsed_ms=outcome.elapsed_ms,
            truncated=outcome.truncated,
            message=self._build_message(groups, len(affected_bans), clean_rows, missing),
            account_status=acct_check.result,
        )

    # ------------------------------------------------------------------ account status

    def _check_account_status(self, query_bans: Sequence[str]) -> _AccountStatusCheck:
        """Second, independent check: does the account's status agree between OM, C360 and BRIM?

        A failure here must not take down the primary reconciliation result, so any exception is
        reported inside the section rather than propagated.
        """
        if not self._config.account_status_table.strip():
            return _AccountStatusCheck(None, set())

        try:
            outcome = self._repository.fetch_account_status_by_bans(query_bans)

            mismatched: List[Dict[str, Any]] = []
            found: Set[str] = set()
            for row in outcome.rows:
                ban = row.get(self._config.account_status_ban_column)
                found.add(ban_util.normalize("" if ban is None else str(ban)))
                if account_status_evaluator.is_mismatch(
                        row.get(self._config.account_status_om_column),
                        row.get(self._config.account_status_c360_column)):
                    mismatched.append(row)

            log.info("Account status check: %d of %d row(s) mismatch between OM and C360",
                     len(mismatched), len(outcome.rows))

            if mismatched:
                verb = " account has" if len(mismatched) == 1 else " accounts have"
                message = (f"{len(mismatched)}{verb} an account status mismatch between "
                           f"OM and C360.")
            else:
                message = "No account status mismatches found."

            return _AccountStatusCheck(self._account_status_result(
                mismatches=len(mismatched),
                columns=outcome.columns,
                data=mismatched,
                message=message), found)

        except Exception as e:  # noqa: BLE001 - the primary result must survive this check failing
            log.error("Account status check failed (primary reconciliation result is unaffected): "
                      "%s", e, exc_info=True)
            return _AccountStatusCheck(self._account_status_result(
                mismatches=0, columns=[], data=[],
                message=f"Account status check failed: {e}"), set())

    def _account_status_result(self, mismatches: int, columns: List[str],
                               data: List[Dict[str, Any]], message: str) -> AccountStatusResult:
        """Builds the section, including whether Resolve can be offered at all.

        ``resolvable`` is answered from configuration rather than assumed, so a console running
        without ServiceNow credentials shows a disabled button and says why, instead of offering
        one that always fails.
        """
        config = self._config
        resolvable = config.servicenow_configured()
        return AccountStatusResult(
            rule=f"{config.account_status_om_column} != {config.account_status_c360_column} "
                 f"(case-insensitive)",
            resolvable=resolvable,
            resolve_hint=None if resolvable else (
                f"Resolve is unavailable: ServiceNow is {config.servicenow_resolve_state()}."),
            mismatches=mismatches,
            ban_column=config.account_status_ban_column,
            columns=columns,
            data=data,
            message=message)

    # ------------------------------------------------------------------ write-back

    def resolve(self, requested_bans: Optional[Sequence[Optional[str]]]) -> ResolveResponse:
        """Pushes OM's account status into C360 for each BAN, via ServiceNow.

        Partial success is normal, so every account's outcome is reported rather than the first
        failure aborting the batch.
        """
        cleaned = ban_util.clean(requested_bans)
        if not cleaned:
            raise ValidationException('Provide at least one BAN in the "bans" array.')
        if len(cleaned) > self._config.max_bans:
            raise ValidationException(
                f"Too many BANs: {len(cleaned)} were supplied but the limit is "
                f"{self._config.max_bans}.")
        if self._servicenow is None:
            raise ConfigurationException(
                "The ServiceNow client is not wired up, so nothing can be resolved.")

        results = [ResolveResult(**vars(self._servicenow.sync_om_c360(ban))) for ban in cleaned]
        resolved = sum(1 for r in results if r.ok)
        failed = len(results) - resolved

        log.info("Resolve requested for %d BAN(s): %d synced, %d failed",
                 len(cleaned), resolved, failed)

        if failed == 0:
            message = (f"{resolved} account{'' if resolved == 1 else 's'} synced from OM to C360.")
        elif resolved == 0:
            message = f"None of the {failed} account(s) could be synced."
        else:
            message = f"{resolved} account(s) synced, {failed} failed."

        return ResolveResponse(requested=len(cleaned), resolved=resolved, failed=failed,
                               results=results, message=message)

    # ------------------------------------------------------------------ helpers

    def _validate(self, bans: Sequence[str]) -> None:
        if not bans:
            raise ValidationException('Provide at least one BAN in the "bans" array.')
        if len(bans) > self._config.max_bans:
            raise ValidationException(
                f"Too many BANs: {len(bans)} were supplied but the limit is "
                f"{self._config.max_bans}. Raise query.maxBans if this is intentional.")
        for ban in bans:
            if len(ban) > 128:
                raise ValidationException(f"BAN '{ban[:32]}…' is longer than 128 characters.")

    def _assert_columns_present(self, columns: Sequence[str]) -> None:
        """Fails loudly, and usefully, when a configured column does not exist in the table.

        Without this a repointed table would quietly report every row as clean, because a missing
        column reads as null on both sides of a comparison. The actual column list is included
        because that is the one thing an operator needs in order to fix it.
        """
        absent = [c for c in self._evaluator.required_columns() if c not in columns]
        if not absent:
            return
        noun = "Column " if len(absent) == 1 else "Columns "
        verb = " is" if len(absent) == 1 else " are"
        raise ConfigurationException(
            f"{noun}{', '.join(absent)}{verb} not in {self._repository.target_table()}. "
            f"Check the bigquery.banColumn / bigquery.issue.* settings. "
            f"Available columns: {', '.join(columns)}")

    def _build_message(self, groups: Sequence[IssueGroup], affected_bans: int,
                       clean_rows: int, missing: Sequence[str]) -> str:
        parts: List[str] = []
        if not groups:
            parts.append("No discrepancies found.")
            if clean_rows > 0:
                verb = " row is" if clean_rows == 1 else " rows are"
                parts.append(f"{clean_rows}{verb} fully reconciled across all three checks.")
        else:
            verb = " account has " if affected_bans == 1 else " accounts have "
            kinds = "1 issue" if len(groups) == 1 else f"{len(groups)} kinds of issue"
            detail = ", ".join(f"{g.row_count} x {g.title}" for g in groups)
            parts.append(f"{affected_bans}{verb}{kinds}: {detail}.")
            if clean_rows > 0:
                was = " was" if clean_rows == 1 else "s were"
                parts.append(f"{clean_rows} clean row{was} filtered out.")

        missing_text = self._missing_text(missing)
        if missing_text:
            parts.append(missing_text)
        return " ".join(parts)

    @staticmethod
    def _missing_text(missing: Sequence[str]) -> str:
        if not missing:
            return ""
        verb = "BAN was" if len(missing) == 1 else "BANs were"
        # Keep the message readable when someone pastes a thousand unknown accounts.
        shown = list(missing[:10])
        text = f"{len(missing)} {verb} not found in the reconciliation table: {', '.join(shown)}"
        if len(missing) > len(shown):
            text += f" (+{len(missing) - len(shown)} more)"
        return text + "."

    def issue_rules(self) -> str:
        """All three active rules, used by the health endpoint."""
        return self._evaluator.describe()
