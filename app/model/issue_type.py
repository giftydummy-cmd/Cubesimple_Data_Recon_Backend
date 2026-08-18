"""The three discrepancies ``/check-bans`` looks for, all of them derived from a single row of
``bigquery.table``.

The rules themselves live in :mod:`app.util.issue_evaluator`; this enum carries only what the
console needs in order to render the finding.

One row can raise more than one of these — in the current data a row whose product could not be
matched almost always has an empty BRIM feature code as well, so it raises both
:attr:`IssueType.PRODUCT_ID_MISMATCH` and :attr:`IssueType.FEATURE_CODE_MISMATCH`. Each issue is
reported in its own group, so such a row legitimately appears twice.
"""

from __future__ import annotations

from enum import Enum


class Severity:
    """Matches the console's ``sev-High`` / ``sev-Medium`` styling."""

    HIGH = "High"
    MEDIUM = "Medium"


class IssueType(Enum):
    """Declaration order is the order the console lists the issues in."""

    #: The product itself could not be tied together across the two systems, which is why the
    #: feature-level columns on the same row are usually empty too. Highest severity: nothing
    #: downstream of it can be trusted.
    PRODUCT_ID_MISMATCH = (
        "Product ID mismatch",
        "The product could not be matched between OM and BRIM.",
        Severity.HIGH)

    #: The feature exists on both sides but they disagree on whether it is active. Medium: billing
    #: and provisioning are describing the same feature, just in different states.
    FEATURE_CODE_STATE_MISMATCH = (
        "Feature code state mismatch",
        "OM and BRIM disagree on the feature's state.",
        Severity.MEDIUM)

    #: The feature codes themselves differ, so the two systems are not describing the same feature
    #: at all. High, for the same reason as a product mismatch.
    FEATURE_CODE_MISMATCH = (
        "Feature code mismatch",
        "The feature code differs between OM and BRIM.",
        Severity.HIGH)

    def __init__(self, title: str, summary: str, severity: str) -> None:
        self.title = title
        self.summary = summary
        self.severity = severity

    @property
    def code(self) -> str:
        """Stable machine-readable identifier; the enum name doubles as the issue code."""
        return self.name
