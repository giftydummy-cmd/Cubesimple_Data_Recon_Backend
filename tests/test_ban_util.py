"""Plain unit tests, ported from BanUtilTest.

Deliberately no application startup: building the container would create the BigQuery client and
run the connectivity query, which must not happen during a test run.
"""

from app.util import ban_util


def test_clean_trims_drops_blanks_and_deduplicates():
    assert ban_util.clean(["  BAN001 ", "", None, "BAN002", "BAN001"]) == ["BAN001", "BAN002"]


def test_clean_of_none_is_empty():
    assert ban_util.clean(None) == []


def test_normalize_upper_cases_and_trims():
    assert ban_util.normalize("  ban001 ") == "BAN001"
    assert ban_util.normalize(None) == ""


def test_normalize_all_deduplicates_case_collisions():
    assert ban_util.normalize_all(["ban001", "BAN001", "Ban002"]) == ["BAN001", "BAN002"]
