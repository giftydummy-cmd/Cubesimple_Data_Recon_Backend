"""End-to-end tests of the HTTP layer over a fake repository.

The real :class:`~app.service.reconciliation.ReconciliationService` runs, so these cover the whole
rule -- issue grouping, clean-row suppression, missing BANs, the account-status section, and the
error bodies -- with BigQuery replaced by a stub. Nothing here touches the network.
"""

from typing import Any, Dict, List, Optional, Sequence

import pytest
from fastapi.testclient import TestClient

from app.config.app_config import AppConfig
from app.config.container import get_config, get_service, get_startup_check
from app.integration.servicenow import SyncResult
from app.main import create_app
from app.model.domain import QueryOutcome
from app.service.reconciliation import ISSUE_CODES_KEY, ReconciliationService

PROPS = {
    "bigquery.projectId": "chatbot-496406",
    "bigquery.dataset": "recon",
    "bigquery.table": "updated_three_issues",
    "bigquery.banColumn": "BAN",
    "bigquery.accountStatusTable": "account_status",
    "servicenow.username": "someone@brightspeed.com",
    "servicenow.password": "secret",
    "static.dir": "does-not-exist",
}
CONFIG = AppConfig(PROPS)

RECON_COLUMNS = ["BAN", "Status", "FC_Status_Clean", "Brim_FC_State",
                 "OM_Feature_Code", "BRIM_Feature_Code", "Feature_Name"]

# BAN001 is clean; BAN002 raises all three; BAN003 raises only the feature-code rule.
RECON_ROWS = [
    {"BAN": "BAN001", "Status": "Match Found", "FC_Status_Clean": "Active",
     "Brim_FC_State": "ACTIVE", "OM_Feature_Code": "FTTP", "BRIM_Feature_Code": "fttp",
     "Feature_Name": "Broadband"},
    {"BAN": "BAN002", "Status": "No Match", "FC_Status_Clean": "Active",
     "Brim_FC_State": "Inactive", "OM_Feature_Code": "FTTP", "BRIM_Feature_Code": "OTHER",
     "Feature_Name": "Broadband"},
    {"BAN": "BAN003", "Status": "Match Found", "FC_Status_Clean": "Active",
     "Brim_FC_State": "ACTIVE", "OM_Feature_Code": "VOICE", "BRIM_Feature_Code": "",
     "Feature_Name": "Voice"},
]

STATUS_COLUMNS = ["Billing_Account_Number", "OM_Account_Status",
                  "C360_Account_Status", "BRIM_Account_Status"]
STATUS_ROWS = [
    # agree: not reported
    {"Billing_Account_Number": "BAN001", "OM_Account_Status": "Active",
     "C360_Account_Status": "Active", "BRIM_Account_Status": "Active"},
    # the case om_c360_sync repairs: OM ahead of C360
    {"Billing_Account_Number": "BAN002", "OM_Account_Status": "Active",
     "C360_Account_Status": "Inactive", "BRIM_Account_Status": "Active"},
    # OM and C360 agree, only BRIM differs: no longer reported, since BRIM is context not rule
    {"Billing_Account_Number": "BAN003", "OM_Account_Status": "Active",
     "C360_Account_Status": "Active", "BRIM_Account_Status": "Inactive"},
]


class FakeRepository:
    """Stands in for BigQuery. ``status_error`` makes the account-status query blow up."""

    def __init__(self, rows: Optional[List[Dict[str, Any]]] = None,
                 columns: Optional[List[str]] = None,
                 status_error: bool = False) -> None:
        self.rows = RECON_ROWS if rows is None else rows
        self.columns = RECON_COLUMNS if columns is None else columns
        self.status_error = status_error
        self.seen_bans: List[str] = []

    def fetch_by_bans(self, bans: Sequence[str]) -> QueryOutcome:
        self.seen_bans = list(bans)
        matched = [r for r in self.rows if str(r.get("BAN", "")).upper() in set(bans)]
        return QueryOutcome(self.columns, matched, "SELECT * FROM t", "job-1", 12, False)

    def fetch_account_status_by_bans(self, bans: Sequence[str]) -> QueryOutcome:
        if self.status_error:
            raise RuntimeError("status table is on fire")
        matched = [r for r in STATUS_ROWS
                   if str(r["Billing_Account_Number"]).upper() in set(bans)]
        return QueryOutcome(STATUS_COLUMNS, matched, "SELECT * FROM s", "job-2", 5, False)

    def target_table(self) -> str:
        return CONFIG.target_table()


class FakeStartupCheck:
    bigquery_status = "CONNECTED"

    @staticmethod
    def uptime_seconds() -> int:
        return 1


class FakeServiceNow:
    """Stands in for the ServiceNow instance. ``outcomes`` maps a BAN to ok/failed."""

    def __init__(self, outcomes: Optional[Dict[str, bool]] = None) -> None:
        self.outcomes = outcomes or {}
        self.synced: List[str] = []

    def sync_om_c360(self, ban: str) -> SyncResult:
        self.synced.append(ban)
        if self.outcomes.get(ban, True):
            return SyncResult(ban, True, 200, "C360 status synced from OM.")
        return SyncResult(ban, False, 404, f"ServiceNow has no om_c360_sync record for BAN {ban}.")

    def close(self) -> None:
        pass


def client_for(repository: FakeRepository, config: AppConfig = CONFIG,
               servicenow: Optional[FakeServiceNow] = None) -> TestClient:
    app = create_app(config)
    service = ReconciliationService(repository, config, servicenow or FakeServiceNow())
    app.dependency_overrides[get_config] = lambda: config
    app.dependency_overrides[get_service] = lambda: service
    app.dependency_overrides[get_startup_check] = FakeStartupCheck
    # No context manager: startup would build the real container and call BigQuery.
    return TestClient(app)


@pytest.fixture
def client() -> TestClient:
    return client_for(FakeRepository())


def groups_of(body) -> Dict[str, Any]:
    return {g["code"]: g for g in body["issues"]}


# ---------------------------------------------------------------- issue grouping

def test_clean_rows_are_counted_but_never_returned(client):
    body = client.post("/api/check-bans", json={"bans": ["BAN001", "BAN002", "BAN003"]}).json()

    assert body["cleanRows"] == 1
    returned = [row["BAN"] for g in body["issues"] for row in g["data"]]
    assert "BAN001" not in returned


def test_each_issue_becomes_its_own_group(client):
    body = client.post("/api/check-bans", json={"bans": ["BAN001", "BAN002", "BAN003"]}).json()
    groups = groups_of(body)

    assert set(groups) == {"PRODUCT_ID_MISMATCH", "FEATURE_CODE_STATE_MISMATCH",
                           "FEATURE_CODE_MISMATCH"}
    assert groups["PRODUCT_ID_MISMATCH"]["severity"] == "High"
    assert groups["FEATURE_CODE_STATE_MISMATCH"]["severity"] == "Medium"
    assert groups["FEATURE_CODE_MISMATCH"]["rowCount"] == 2   # BAN002 and BAN003


def test_groups_are_listed_in_a_stable_order(client):
    body = client.post("/api/check-bans", json={"bans": ["BAN002"]}).json()
    assert [g["code"] for g in body["issues"]] == [
        "PRODUCT_ID_MISMATCH", "FEATURE_CODE_STATE_MISMATCH", "FEATURE_CODE_MISMATCH"]


def test_a_row_raising_two_issues_appears_under_both_and_says_so(client):
    body = client.post("/api/check-bans", json={"bans": ["BAN002"]}).json()
    groups = groups_of(body)

    for code in groups:
        row = groups[code]["data"][0]
        assert row["BAN"] == "BAN002"
        # Every copy carries the full set of findings, so one card can show the others.
        assert row[ISSUE_CODES_KEY] == ["PRODUCT_ID_MISMATCH", "FEATURE_CODE_STATE_MISMATCH",
                                        "FEATURE_CODE_MISMATCH"]


def test_the_issue_codes_key_is_not_advertised_as_a_column(client):
    body = client.post("/api/check-bans", json={"bans": ["BAN002"]}).json()
    assert ISSUE_CODES_KEY not in body["columns"]
    assert all(ISSUE_CODES_KEY not in g["columns"] for g in body["issues"])


def test_an_issue_nobody_raised_is_omitted(client):
    body = client.post("/api/check-bans", json={"bans": ["BAN003"]}).json()
    assert list(groups_of(body)) == ["FEATURE_CODE_MISMATCH"]


def test_counts_distinguish_rows_from_accounts(client):
    body = client.post("/api/check-bans", json={"bans": ["BAN001", "BAN002", "BAN003"]}).json()

    assert body["totalScanned"] == 3
    assert body["affectedBans"] == 2      # BAN002 and BAN003; BAN001 is clean
    assert body["rowsReturned"] == 3
    # BAN002 raises three, BAN003 raises one: a row raising two issues counts twice.
    assert body["totalIssues"] == 4
    assert groups_of(body)["FEATURE_CODE_MISMATCH"]["banCount"] == 2


def test_compact_columns_are_the_ones_the_rule_compared(client):
    body = client.post("/api/check-bans", json={"bans": ["BAN002"]}).json()
    columns = groups_of(body)["FEATURE_CODE_MISMATCH"]["columns"]

    assert columns[0] == "BAN"
    assert "OM_Feature_Code" in columns and "BRIM_Feature_Code" in columns


def test_message_summarises_each_group(client):
    body = client.post("/api/check-bans", json={"bans": ["BAN001", "BAN002", "BAN003"]}).json()
    assert "2 accounts have 3 kinds of issue" in body["message"]
    assert "1 clean row was filtered out." in body["message"]


def test_a_fully_clean_result_says_so(client):
    body = client.post("/api/check-bans", json={"bans": ["BAN001"]}).json()
    assert body["issues"] == []
    assert body["message"].startswith("No discrepancies found.")
    assert "fully reconciled across all three checks" in body["message"]


def test_response_uses_the_camel_case_contract_the_frontend_reads(client):
    body = client.post("/api/check-bans", json={"bans": ["BAN002"]}).json()

    for key in ("totalScanned", "totalIssues", "affectedBans", "cleanRows", "rowsReturned",
                "missingBans", "banColumn", "columns", "issues", "sql", "jobId", "elapsedMs",
                "truncated", "message", "accountStatus"):
        assert key in body, key
    for key in ("code", "title", "summary", "rule", "severity", "columns", "rowCount",
                "banCount", "data"):
        assert key in body["issues"][0], key


def test_bans_are_normalised_before_the_query_runs():
    repository = FakeRepository()
    client_for(repository).post("/api/check-bans", json={"bans": [" ban002 ", "BAN002", "ban003"]})
    assert repository.seen_bans == ["BAN002", "BAN003"]


# ---------------------------------------------------------------- account status

def test_account_status_section_reports_only_om_vs_c360_mismatches(client):
    section = client.post("/api/check-bans",
                          json={"bans": ["BAN001", "BAN002", "BAN003"]}).json()["accountStatus"]

    assert section["mismatches"] == 1
    assert section["data"][0]["Billing_Account_Number"] == "BAN002"
    assert "OM and C360" in section["message"]


def test_brim_disagreeing_alone_is_not_reported(client):
    # BAN003 has OM == C360 and only BRIM differing. BRIM is shown for context but does not decide,
    # because the ServiceNow write-back only repairs the OM/C360 pair.
    section = client.post("/api/check-bans", json={"bans": ["BAN003"]}).json()["accountStatus"]
    assert section["mismatches"] == 0


def test_the_account_status_section_is_the_only_resolvable_issue(client):
    body = client.post("/api/check-bans", json={"bans": ["BAN002"]}).json()

    assert body["accountStatus"]["resolvable"] is True
    assert body["accountStatus"]["resolveHint"] is None
    assert body["accountStatus"]["code"] == "ACCOUNT_STATUS_MISMATCH"
    assert "OM_Account_Status != C360_Account_Status" in body["accountStatus"]["rule"]

    for group in body["issues"]:
        assert group["resolvable"] is False
        assert "No write-back exists" in group["resolveHint"]


def test_resolve_is_not_offered_when_servicenow_is_unconfigured():
    config = AppConfig({k: v for k, v in PROPS.items() if not k.startswith("servicenow.")})
    body = client_for(FakeRepository(), config).post(
        "/api/check-bans", json={"bans": ["BAN002"]}).json()

    assert body["accountStatus"]["resolvable"] is False
    assert "not configured" in body["accountStatus"]["resolveHint"]


def test_a_ban_only_in_the_status_table_is_not_reported_missing():
    body = client_for(FakeRepository(rows=[])).post(
        "/api/check-bans", json={"bans": ["BAN002"]}).json()
    assert body["missingBans"] == []


def test_unknown_bans_are_listed_as_missing(client):
    body = client.post("/api/check-bans", json={"bans": ["BAN404"]}).json()
    assert body["missingBans"] == ["BAN404"]
    assert "not found" in body["message"]


def test_account_status_failure_does_not_break_the_main_result():
    body = client_for(FakeRepository(status_error=True)).post(
        "/api/check-bans", json={"bans": ["BAN002"]}).json()

    assert body["totalIssues"] == 3
    assert body["accountStatus"]["message"].startswith("Account status check failed:")


# ---------------------------------------------------------------- resolve (ServiceNow)

def test_resolve_syncs_each_requested_ban():
    servicenow = FakeServiceNow()
    response = client_for(FakeRepository(), servicenow=servicenow).post(
        "/api/resolve", json={"bans": ["BAN002", "BAN007"]})
    body = response.json()

    assert response.status_code == 200
    assert servicenow.synced == ["BAN002", "BAN007"]
    assert body["requested"] == 2 and body["resolved"] == 2 and body["failed"] == 0
    assert body["message"] == "2 accounts synced from OM to C360."
    assert [r["ban"] for r in body["results"]] == ["BAN002", "BAN007"]
    assert all(r["ok"] for r in body["results"])


def test_one_failure_does_not_abort_the_batch():
    # Partial success is normal: one account 404ing must not cost the other its sync.
    servicenow = FakeServiceNow({"BAN007": False})
    body = client_for(FakeRepository(), servicenow=servicenow).post(
        "/api/resolve", json={"bans": ["BAN002", "BAN007"]}).json()

    assert servicenow.synced == ["BAN002", "BAN007"]
    assert body["resolved"] == 1 and body["failed"] == 1
    assert body["message"] == "1 account(s) synced, 1 failed."
    failed = [r for r in body["results"] if not r["ok"]][0]
    assert failed["ban"] == "BAN007" and failed["status"] == 404


def test_resolve_deduplicates_and_trims_bans():
    servicenow = FakeServiceNow()
    client_for(FakeRepository(), servicenow=servicenow).post(
        "/api/resolve", json={"bans": [" BAN002 ", "BAN002", ""]})
    assert servicenow.synced == ["BAN002"]


def test_resolve_rejects_an_empty_list(client):
    response = client.post("/api/resolve", json={"bans": []})
    assert response.status_code == 400
    assert "at least one BAN" in response.json()["error"]


def test_resolve_rejects_a_malformed_body(client):
    assert client.post("/api/resolve", content=b"").status_code == 400
    assert client.post("/api/resolve", content=b"{oops").status_code == 400


def test_resolve_respects_the_ban_limit(client):
    response = client.post("/api/resolve", json={"bans": [f"B{i:05d}" for i in range(1001)]})
    assert response.status_code == 400
    assert "limit is 1000" in response.json()["error"]


# ---------------------------------------------------------------- error bodies

def test_empty_body_is_a_400_with_the_operator_facing_message(client):
    response = client.post("/api/check-bans", content=b"")
    assert response.status_code == 400
    assert response.json()["code"] == "INVALID_REQUEST"
    assert "Request body is empty" in response.json()["error"]


def test_malformed_json_is_a_400_not_a_500(client):
    response = client.post("/api/check-bans", content=b"{not json",
                           headers={"Content-Type": "application/json"})
    assert response.status_code == 400
    assert "not valid JSON" in response.json()["error"]


def test_no_bans_is_a_400(client):
    response = client.post("/api/check-bans", json={"bans": []})
    assert response.status_code == 400
    assert "at least one BAN" in response.json()["error"]


def test_too_many_bans_is_a_400(client):
    response = client.post("/api/check-bans",
                           json={"bans": [f"BAN{i:05d}" for i in range(1001)]})
    assert response.status_code == 400
    assert "query.maxBans" in response.json()["error"]


def test_a_repointed_table_reports_every_missing_rule_column():
    # Without this check a wrong table would silently report every row as clean, because a missing
    # column reads as null on both sides of the comparison.
    repository = FakeRepository(columns=["BAN", "Status", "Something_Else"])
    response = client_for(repository).post("/api/check-bans", json={"bans": ["BAN002"]})

    assert response.status_code == 500
    error = response.json()["error"]
    assert response.json()["code"] == "CONFIGURATION_ERROR"
    assert "FC_Status_Clean" in error and "BRIM_Feature_Code" in error
    assert "Available columns: BAN, Status, Something_Else" in error


def test_error_bodies_omit_a_null_detail(client):
    assert "detail" not in client.post("/api/check-bans", json={"bans": []}).json()


def test_unknown_path_is_a_json_404(client):
    response = client.get("/nope")
    assert response.status_code == 404
    assert response.json()["code"] == "NOT_FOUND"


def test_wrong_method_is_a_json_405(client):
    response = client.get("/api/check-bans")
    assert response.status_code == 405
    assert response.json()["code"] == "METHOD_NOT_ALLOWED"


# ---------------------------------------------------------------- health & docs

def test_health_echoes_the_active_rules(client):
    body = client.get("/health").json()

    assert body["status"] == "UP"
    assert body["bigQuery"] == "CONNECTED"
    assert body["table"] == "chatbot-496406.recon.updated_three_issues"
    assert 'Status is not "Match Found"' in body["issueRules"]
    assert "OM_Feature_Code != BRIM_Feature_Code" in body["issueRules"]
    assert "pythonVersion" in body


def test_api_responses_are_not_cached(client):
    assert client.get("/health").headers["Cache-Control"] == "no-store"


def test_openapi_schema_is_served(client):
    schema = client.get("/openapi.json").json()
    assert "/api/check-bans" in schema["paths"]


def test_swagger_ui_redirects_to_the_fastapi_docs(client):
    response = client.get("/swagger-ui.html", follow_redirects=False)
    assert response.status_code == 307
    assert response.headers["location"] == "/docs"


# ---------------------------------------------------------------- frontend fallback

@pytest.fixture
def spa_client(tmp_path) -> TestClient:
    """A client for an app that *does* have a frontend build to fall back to."""
    (tmp_path / "index.html").write_text("<!doctype html><title>Data Recon</title>")
    (tmp_path / "app.js").write_text("console.log('hi')")

    config = AppConfig(PROPS | {"static.dir": str(tmp_path)})
    return client_for(FakeRepository(), config)


def test_frontend_assets_are_served(spa_client):
    assert spa_client.get("/app.js").text == "console.log('hi')"


def test_root_serves_index_html(spa_client):
    assert "Data Recon" in spa_client.get("/").text


def test_client_side_routes_fall_back_to_index_html(spa_client):
    response = spa_client.get("/some/deep/spa/route")
    assert response.status_code == 200
    assert "Data Recon" in response.text


def test_the_spa_fallback_never_swallows_api_paths(spa_client):
    # An HTML page would be useless to an API caller, so /api keeps returning JSON errors even
    # when a frontend build is present.
    unknown = spa_client.get("/api/nope")
    assert unknown.status_code == 404
    assert unknown.json()["code"] == "NOT_FOUND"

    wrong_method = spa_client.get("/api/check-bans")
    assert wrong_method.status_code == 405
    assert wrong_method.json()["code"] == "METHOD_NOT_ALLOWED"
    assert "POST" in wrong_method.json()["error"]


def test_the_api_still_works_with_a_frontend_present(spa_client):
    body = spa_client.post("/api/check-bans", json={"bans": ["BAN002"]}).json()
    assert body["totalIssues"] == 3
