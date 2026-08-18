"""The three rules decide what an operator sees, so each one is pinned down here — including the
case-insensitivity that stops the whole table reading as a state mismatch."""

import pytest

from app.config.app_config import AppConfig
from app.model.issue_type import IssueType
from app.util.issue_evaluator import IssueEvaluator, canon

PROPS = {
    "bigquery.projectId": "chatbot-496406",
    "bigquery.dataset": "recon",
    "bigquery.table": "updated_three_issues",
    "bigquery.banColumn": "BAN",
}

CLEAN_ROW = {
    "BAN": "300814193",
    "Status": "Match Found",
    "FC_Status_Clean": "Active",
    "Brim_FC_State": "ACTIVE",          # different spelling, same state
    "OM_Feature_Code": "FTTP100",
    "BRIM_Feature_Code": "fttp100",     # different case, same code
}


def evaluator(**overrides) -> IssueEvaluator:
    return IssueEvaluator(AppConfig({**PROPS, **overrides}))


def row(**changes):
    return {**CLEAN_ROW, **changes}


# ---------------------------------------------------------------- the rules

def test_a_fully_matching_row_raises_nothing():
    assert evaluator().evaluate(CLEAN_ROW) == []


def test_comparisons_ignore_case_and_whitespace():
    # Without this the two systems' spellings would flag every row in the table.
    assert evaluator().evaluate(row(Brim_FC_State="  active  ", BRIM_Feature_Code=" FTTP100 ")) == []


def test_status_other_than_match_found_is_a_product_mismatch():
    assert evaluator().evaluate(row(Status="No Match")) == [IssueType.PRODUCT_ID_MISMATCH]


def test_differing_feature_state_is_a_state_mismatch():
    assert evaluator().evaluate(row(Brim_FC_State="Inactive")) == [
        IssueType.FEATURE_CODE_STATE_MISMATCH]


def test_differing_feature_code_is_a_code_mismatch():
    assert evaluator().evaluate(row(BRIM_Feature_Code="OTHER")) == [IssueType.FEATURE_CODE_MISMATCH]


def test_a_row_can_raise_all_three_in_declaration_order():
    issues = evaluator().evaluate(
        row(Status="No Match", Brim_FC_State="Inactive", BRIM_Feature_Code="OTHER"))
    assert issues == [IssueType.PRODUCT_ID_MISMATCH,
                      IssueType.FEATURE_CODE_STATE_MISMATCH,
                      IssueType.FEATURE_CODE_MISMATCH]


def test_a_value_present_on_one_side_only_is_a_mismatch():
    # BRIM not carrying the feature OM provisioned is exactly what this console exists to surface.
    assert IssueType.FEATURE_CODE_MISMATCH in evaluator().evaluate(row(BRIM_Feature_Code=""))
    assert IssueType.FEATURE_CODE_MISMATCH in evaluator().evaluate(row(BRIM_Feature_Code=None))


def test_two_empty_values_are_not_a_mismatch():
    # There is nothing to disagree about.
    issues = evaluator().evaluate(row(OM_Feature_Code="", BRIM_Feature_Code=None))
    assert IssueType.FEATURE_CODE_MISMATCH not in issues


def test_a_missing_column_reads_as_empty_on_both_sides():
    assert IssueType.FEATURE_CODE_MISMATCH not in evaluator().evaluate(
        {"BAN": "1", "Status": "Match Found", "FC_Status_Clean": "A", "Brim_FC_State": "a"})


@pytest.mark.parametrize("value,expected", [
    (None, ""), ("", ""), ("   ", ""), (" Active ", "ACTIVE"), (100, "100"),
])
def test_canon_collapses_blanks_and_upper_cases(value, expected):
    assert canon(value) == expected


# ---------------------------------------------------------------- presentation

def test_rules_name_the_real_columns():
    ev = evaluator(**{"bigquery.issue.statusColumn": "Site_Match_Status"})
    assert ev.rule_for(IssueType.PRODUCT_ID_MISMATCH) == 'Site_Match_Status is not "Match Found"'
    assert ev.rule_for(IssueType.FEATURE_CODE_MISMATCH) == \
        "OM_Feature_Code != BRIM_Feature_Code (case-insensitive)"


def test_describe_lists_all_three_rules():
    described = evaluator().describe()
    for issue in IssueType:
        assert issue.code in described


def test_compact_columns_start_with_the_ban_and_drop_absent_columns():
    available = ["BAN", "Status", "OM_Feature_Code", "BRIM_Feature_Code", "Unrelated"]
    columns = evaluator().compact_columns_for(IssueType.FEATURE_CODE_MISMATCH, available)

    assert columns[0] == "BAN"
    assert "OM_Feature_Code" in columns and "BRIM_Feature_Code" in columns
    assert "Feature_Name" not in columns      # not in this table
    assert "Unrelated" not in columns
    assert len(columns) == len(set(columns))  # de-duplicated


def test_required_columns_cover_every_rule():
    assert evaluator().required_columns() == [
        "BAN", "Status", "FC_Status_Clean", "Brim_FC_State", "OM_Feature_Code", "BRIM_Feature_Code"]


def test_issue_metadata_matches_the_console_styling():
    assert IssueType.PRODUCT_ID_MISMATCH.severity == "High"
    assert IssueType.FEATURE_CODE_STATE_MISMATCH.severity == "Medium"
    assert IssueType.PRODUCT_ID_MISMATCH.code == "PRODUCT_ID_MISMATCH"
    assert IssueType.PRODUCT_ID_MISMATCH.title == "Product ID mismatch"
