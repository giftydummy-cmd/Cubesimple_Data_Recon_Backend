"""The three reconciliation rules, in one place.

Every rule reads a single row of ``bigquery.table`` and answers one question, so a row can raise
none, one, two or all three issues and is reported under each one it raises.

1. **Product ID mismatch** — the status column does not say "Match Found".
2. **Feature code state mismatch** — the OM feature state and the BRIM feature state differ.
3. **Feature code mismatch** — the OM feature code and the BRIM feature code differ.

**Comparisons are case-insensitive and whitespace-trimmed.** This is not a nicety: the two systems
spell the same state differently — OM writes ``Active`` into ``FC_Status_Clean`` while BRIM writes
``ACTIVE`` into ``Brim_FC_State`` — so a literal comparison flags every single row in the table as
a state mismatch.

An empty value on one side and a real value on the other *is* a mismatch: BRIM not carrying the
feature OM provisioned is exactly the discrepancy this console exists to surface. Two empty values
are not a mismatch — there is nothing to disagree about.
"""

from __future__ import annotations

from typing import Any, Dict, List, Sequence

from app.config.app_config import AppConfig
from app.model.issue_type import IssueType

# Extra columns shown in an issue's compact table because they explain *why* the rule fired.
# Purely cosmetic — anything not present in the table is silently dropped — so these are constants
# rather than another six configuration knobs.
PRODUCT_CONTEXT = ["Service_Indentifier", "OM_Product_ID", "BRIM_Product_ID", "Match_Source"]
FEATURE_STATE_CONTEXT = ["Feature_Name", "OM_Feature_Code", "FC_State"]
FEATURE_CODE_CONTEXT = ["Feature_Name", "BRIM_Feature_Description", "Data_Source_Match"]


def canon(value: Any) -> str:
    """None, empty and whitespace all collapse to ``""``; everything else is trimmed and
    upper-cased. This is what makes ``Active`` and ``ACTIVE`` the same state."""
    return "" if value is None else str(value).strip().upper()


class IssueEvaluator:

    def __init__(self, config: AppConfig) -> None:
        self._config = config

    def evaluate(self, row: Dict[str, Any]) -> List[IssueType]:
        """Every issue this row raises, in :class:`IssueType` declaration order.

        :return: an empty list when the row is clean, in which case it is never sent to the frontend
        """
        config = self._config
        issues: List[IssueType] = []

        if canon(row.get(config.status_column)) != canon(config.status_match_value):
            issues.append(IssueType.PRODUCT_ID_MISMATCH)
        if canon(row.get(config.fc_status_column)) != canon(row.get(config.brim_fc_state_column)):
            issues.append(IssueType.FEATURE_CODE_STATE_MISMATCH)
        if canon(row.get(config.om_feature_code_column)) != canon(row.get(config.brim_feature_code_column)):
            issues.append(IssueType.FEATURE_CODE_MISMATCH)
        return issues

    def rule_for(self, issue: IssueType) -> str:
        """The rule as a sentence naming the real columns, shown on the issue card and at /health.

        Plain ASCII (``!=``, not ``≠``): this string is read from a Windows terminal via /health as
        often as it is read in the browser, and that console's default code page mangles anything
        outside it.
        """
        config = self._config
        if issue is IssueType.PRODUCT_ID_MISMATCH:
            return f'{config.status_column} is not "{config.status_match_value}"'
        if issue is IssueType.FEATURE_CODE_STATE_MISMATCH:
            return f"{config.fc_status_column} != {config.brim_fc_state_column} (case-insensitive)"
        return f"{config.om_feature_code_column} != {config.brim_feature_code_column} (case-insensitive)"

    def compact_columns_for(self, issue: IssueType, available: Sequence[str]) -> List[str]:
        """Columns for an issue's compact table: the BAN, the two columns the rule compared, and a
        little context. Ordered, de-duplicated, and filtered to what the table actually has — the
        full row is always one "Show all columns" click away.

        :param available: the queried table's real columns, in schema order
        """
        config = self._config
        wanted: List[str] = [config.ban_column]

        if issue is IssueType.PRODUCT_ID_MISMATCH:
            wanted += PRODUCT_CONTEXT + [config.status_column]
        elif issue is IssueType.FEATURE_CODE_STATE_MISMATCH:
            wanted += FEATURE_STATE_CONTEXT + [config.fc_status_column, config.brim_fc_state_column]
        else:
            wanted += FEATURE_CODE_CONTEXT + [config.om_feature_code_column,
                                              config.brim_feature_code_column]

        present = set(available)
        seen: dict[str, None] = {}
        for column in wanted:
            if column in present:
                seen.setdefault(column, None)
        return list(seen)

    def required_columns(self) -> List[str]:
        """The columns without which no rule can be evaluated. Checked once per request so a
        repointed table fails with the real column list rather than silently reporting every row as
        clean."""
        config = self._config
        return [
            config.ban_column,
            config.status_column,
            config.fc_status_column,
            config.brim_fc_state_column,
            config.om_feature_code_column,
            config.brim_feature_code_column,
        ]

    def describe(self) -> str:
        """All three rules on one line, for logs and the health endpoint."""
        return " | ".join(f"{issue.code}: {self.rule_for(issue)}" for issue in IssueType)
