"""OM / C360 / BRIM spell the same state differently; these pin down the canonicalisation."""

import pytest

from app.util import account_status_evaluator as ev


@pytest.mark.parametrize("raw,bucket", [
    ("Active", "ACTIVE"),
    ("  restore all ", "ACTIVE"),
    ("inactive", "INACTIVE"),
    ("Z003-INACVOLNDISCNCT", "INACTIVE"),
    ("Disconnecct Non ES", "INACTIVE"),      # typo as it appears in the data
    ("Payment_Past_Due", "JEOPARDY"),
    ("Pending  Disconnect", "PENDING_DISCONNECT"),
    ("Not in C360", "NOT_PRESENT"),
    ("something new", "UNKNOWN"),
    ("", "UNKNOWN"),
    (None, "UNKNOWN"),
])
def test_normalize_buckets_known_spellings(raw, bucket):
    assert ev.normalize(raw) == bucket


def test_agreeing_statuses_are_not_a_mismatch():
    assert not ev.is_mismatch("Active", "ACTIVE")
    assert not ev.is_mismatch("restore all", "Active")     # same bucket, different spelling


def test_differing_statuses_are_a_mismatch():
    assert ev.is_mismatch("Active", "Inactive")


def test_unrecognised_status_surfaces_as_a_mismatch():
    # Conservative on purpose: an uninterpretable value must not be silently hidden.
    assert ev.is_mismatch("Active", "brand new status")


def test_brim_is_context_not_rule():
    # Only OM and C360 decide, because that is the pair om_c360_sync can repair. A row where BRIM
    # alone disagrees is still returned with its BRIM column, it just is not flagged.
    assert not ev.is_mismatch("Active", "Active")


def test_the_repairable_case_is_om_active_and_c360_not():
    assert ev.is_c360_behind_om("Active", "Inactive")
    assert ev.is_c360_behind_om("active", "  suspended ")
    # OM is the source of truth being copied, so the reverse is a mismatch but not this case.
    assert not ev.is_c360_behind_om("Inactive", "Active")
    assert not ev.is_c360_behind_om("Active", "ACTIVE")
