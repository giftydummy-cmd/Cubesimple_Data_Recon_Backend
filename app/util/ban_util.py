"""Normalisation helpers shared by the service and the repository."""

from __future__ import annotations

from typing import Iterable, List, Optional


def clean(raw: Optional[Iterable[Optional[str]]]) -> List[str]:
    """Trims, drops blanks, and de-duplicates while preserving the caller's ordering."""
    seen: dict[str, None] = {}
    if raw is not None:
        for value in raw:
            if value is None:
                continue
            trimmed = str(value).strip()
            if trimmed:
                seen.setdefault(trimmed, None)
    return list(seen)


def normalize(ban: Optional[str]) -> str:
    """The form used when ``bigquery.banMatchMode=NORMALIZED``."""
    return "" if ban is None else str(ban).strip().upper()


def normalize_all(bans: Iterable[str]) -> List[str]:
    """Normalises every element, de-duplicating collisions that only differed by case."""
    seen: dict[str, None] = {}
    for ban in bans:
        normalized = normalize(ban)
        if normalized:
            seen.setdefault(normalized, None)
    return list(seen)
