"""Internal domain objects. These never reach the wire; the DTOs in :mod:`app.dto.schemas` do."""

from __future__ import annotations

from dataclasses import dataclass
from typing import Any, Dict, List


@dataclass(frozen=True)
class QueryOutcome:
    """Everything the repository learned from one BigQuery job: the rows, the schema behind them,
    and enough job metadata to debug a slow or surprising result."""

    #: Column names in schema order.
    columns: List[str]
    #: One dict per result row, keyed by column name.
    rows: List[Dict[str, Any]]
    #: The exact SQL that was submitted (parameters are shown as ``@bans``).
    sql: str
    #: BigQuery job id, for cross-referencing in the Cloud console.
    job_id: str
    #: Wall-clock duration of the call, in milliseconds.
    elapsed_ms: int
    #: True when more rows existed than ``query.maxRows`` allowed us to read.
    truncated: bool = False
