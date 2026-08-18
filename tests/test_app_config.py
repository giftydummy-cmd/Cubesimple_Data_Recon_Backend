"""Configuration resolution: the precedence chain and the identifier whitelisting that lets the
repository interpolate names straight into SQL."""

import pytest

from app.config.app_config import AppConfig, BanMatchMode, env_name
from app.exception.errors import ConfigurationException
from app.util.properties import parse_properties

BASE = {
    "bigquery.projectId": "chatbot-496406",
    "bigquery.dataset": "recon",
    "bigquery.table": "updated_three_issues",
    "bigquery.banColumn": "BAN",
}


def test_env_name_matches_the_java_mapping():
    assert env_name("bigquery.banColumn") == "BIGQUERY_BAN_COLUMN"
    assert env_name("bigquery.accountStatus.omColumn") == "BIGQUERY_ACCOUNT_STATUS_OM_COLUMN"
    assert env_name("server.port") == "SERVER_PORT"
    assert env_name("query.maxBans") == "QUERY_MAX_BANS"


def test_defaults_apply_when_nothing_is_set():
    config = AppConfig(BASE)
    assert config.server_port == 8787
    assert config.ban_match_mode is BanMatchMode.NORMALIZED
    assert config.max_bans == 1000
    assert config.query_timeout_ms == 120_000


def test_issue_rule_columns_default_to_this_table_s_schema():
    config = AppConfig(BASE)
    assert config.status_column == "Status"
    assert config.status_match_value == "Match Found"
    assert config.fc_status_column == "FC_Status_Clean"
    assert config.brim_fc_state_column == "Brim_FC_State"
    assert config.om_feature_code_column == "OM_Feature_Code"
    assert config.brim_feature_code_column == "BRIM_Feature_Code"


def test_a_blank_status_match_value_falls_back_to_the_default():
    # An empty value would flag every row in the table as a product mismatch, so blank is treated
    # as "not set" rather than as a value.
    assert AppConfig(BASE | {"bigquery.issue.statusMatchValue": "   "}).status_match_value \
        == "Match Found"


def test_issue_columns_are_whitelisted():
    with pytest.raises(ConfigurationException):
        AppConfig(BASE | {"bigquery.issue.fcStatusColumn": "x`; DROP TABLE y--"})


def test_cli_override_beats_environment_and_file(monkeypatch):
    monkeypatch.setenv("BIGQUERY_TABLE", "from_env")
    assert AppConfig(BASE).table == "from_env"
    assert AppConfig(BASE, {"bigquery.table": "from_cli"}).table == "from_cli"


def test_environment_beats_the_properties_file(monkeypatch):
    monkeypatch.setenv("SERVER_PORT", "9999")
    assert AppConfig(BASE | {"server.port": "8787"}).server_port == 9999


def test_missing_required_setting_names_every_way_to_supply_it():
    with pytest.raises(ConfigurationException) as e:
        AppConfig({k: v for k, v in BASE.items() if k != "bigquery.projectId"})
    message = str(e.value)
    assert "bigquery.projectId" in message
    assert "BIGQUERY_PROJECT_ID" in message


def test_column_names_are_whitelisted():
    with pytest.raises(ConfigurationException):
        AppConfig(BASE | {"bigquery.banColumn": "BAN`; DROP TABLE x--"})


def test_table_identifiers_are_whitelisted():
    with pytest.raises(ConfigurationException):
        AppConfig(BASE | {"bigquery.table": "t` UNION SELECT 1--"})


def test_integer_settings_are_range_checked():
    with pytest.raises(ConfigurationException):
        AppConfig(BASE | {"server.port": "70000"})
    with pytest.raises(ConfigurationException):
        AppConfig(BASE | {"server.port": "not-a-number"})


def test_unknown_enum_value_lists_the_valid_ones():
    with pytest.raises(ConfigurationException) as e:
        AppConfig(BASE | {"bigquery.banMatchMode": "SOMEHOW"})
    assert "NORMALIZED" in str(e.value)


def test_qualified_table_is_back_tick_quoted():
    assert AppConfig(BASE).qualified_table() == "`chatbot-496406.recon.updated_three_issues`"


def test_cli_overrides_accept_both_java_and_python_spellings():
    parsed = AppConfig.parse_cli_overrides(["--server.port=9000", "-Dbigquery.table=x", "ignored"])
    assert parsed == {"server.port": "9000", "bigquery.table": "x"}


def test_properties_parser_handles_comments_separators_and_continuations():
    parsed = parse_properties(
        "# a comment\n"
        "! another\n"
        "bigquery.table=updated_three_issues\n"
        "bigquery.issue.statusMatchValue=Match Found\n"
        "with.colon : value\n"
        "with.space   spaced value\n"
        "continued=one \\\n"
        "two\n"
    )
    assert parsed["bigquery.table"] == "updated_three_issues"
    assert parsed["bigquery.issue.statusMatchValue"] == "Match Found"
    assert parsed["with.colon"] == "value"
    assert parsed["with.space"] == "spaced value"
    assert parsed["continued"] == "one two"
