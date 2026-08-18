"""The ServiceNow write-back is the only thing this console changes outside BigQuery, so every
failure mode has to produce an operator-readable message rather than a traceback.

No real HTTP happens here: the session is replaced with a stub.
"""

import pytest
import requests

from app.config.app_config import AppConfig
from app.integration.servicenow import ServiceNowClient

PROPS = {
    "bigquery.projectId": "chatbot-496406",
    "bigquery.dataset": "recon",
    "bigquery.table": "updated_three_issues",
    "bigquery.banColumn": "BAN",
    "servicenow.username": "someone@brightspeed.com",
    "servicenow.password": "secret",
}


class FakeResponse:
    def __init__(self, status_code: int, text: str = "") -> None:
        self.status_code = status_code
        self.text = text

    @property
    def ok(self) -> bool:
        return 200 <= self.status_code < 300


class FakeSession:
    """Records the one call made, and returns a canned response or raises."""

    def __init__(self, response=None, raises=None) -> None:
        self._response = response
        self._raises = raises
        self.calls = []

    def post(self, url, **kwargs):
        self.calls.append((url, kwargs))
        if self._raises:
            raise self._raises
        return self._response

    def close(self):
        pass


def client_for(response=None, raises=None, **overrides):
    client = ServiceNowClient(AppConfig({**PROPS, **overrides}))
    client._session = FakeSession(response, raises)  # noqa: SLF001
    return client


# ---------------------------------------------------------------- the request

def test_the_ban_lands_in_the_path_and_basic_auth_is_used():
    client = client_for(FakeResponse(200))
    client.sync_om_c360("300814193")

    url, kwargs = client._session.calls[0]  # noqa: SLF001
    assert url == ("https://brightspeedtsmnonprod1.service-now.com"
                   "/api/fobr/data_recon/om_c360_sync/300814193")
    assert kwargs["auth"] == ("someone@brightspeed.com", "secret")
    assert kwargs["timeout"] == 30


def test_a_ban_is_percent_encoded_into_the_path():
    # The BAN reaches the URL, so it is encoded rather than trusted.
    client = client_for(FakeResponse(200))
    client.sync_om_c360("a/../b?x=1")

    url, _ = client._session.calls[0]  # noqa: SLF001
    assert url.endswith("/om_c360_sync/a%2F..%2Fb%3Fx%3D1")


def test_surrounding_whitespace_is_trimmed():
    client = client_for(FakeResponse(200))
    client.sync_om_c360("  300814193  ")
    assert client._session.calls[0][0].endswith("/300814193")  # noqa: SLF001


# ---------------------------------------------------------------- outcomes

def test_a_2xx_is_a_success():
    result = client_for(FakeResponse(200)).sync_om_c360("300814193")
    assert result.ok and result.status == 200
    assert result.message == "C360 status synced from OM."


@pytest.mark.parametrize("status", [401, 403])
def test_an_auth_failure_names_the_settings_to_fix(status):
    result = client_for(FakeResponse(status)).sync_om_c360("300814193")
    assert not result.ok and result.status == status
    assert "servicenow.username" in result.message


def test_a_404_names_the_account():
    result = client_for(FakeResponse(404)).sync_om_c360("300814193")
    assert not result.ok
    assert "no om_c360_sync record for BAN 300814193" in result.message


def test_a_500_echoes_a_trimmed_body():
    result = client_for(FakeResponse(500, "  boom\n\n  happened  ")).sync_om_c360("1")
    assert not result.ok and result.status == 500
    assert "boom happened" in result.message


def test_a_huge_error_body_is_truncated():
    result = client_for(FakeResponse(500, "x" * 5000)).sync_om_c360("1")
    assert len(result.message) < 400


def test_a_timeout_says_so_rather_than_raising():
    result = client_for(raises=requests.Timeout()).sync_om_c360("300814193")
    assert not result.ok and result.status is None
    assert "did not respond within 30s" in result.message


def test_an_unreachable_host_says_so_rather_than_raising():
    result = client_for(raises=requests.ConnectionError("dns go boom")).sync_om_c360("1")
    assert not result.ok and result.status is None
    assert "Could not reach ServiceNow" in result.message


# ---------------------------------------------------------------- guard rails

def test_nothing_is_sent_when_the_integration_is_disabled():
    client = client_for(FakeResponse(200), **{"servicenow.enabled": "false"})
    result = client.sync_om_c360("300814193")

    assert not result.ok
    assert client._session.calls == []  # noqa: SLF001
    assert "disabled" in result.message


def test_nothing_is_sent_when_credentials_are_missing():
    client = ServiceNowClient(AppConfig({k: v for k, v in PROPS.items()
                                         if not k.startswith("servicenow.")}))
    client._session = FakeSession(FakeResponse(200))  # noqa: SLF001
    result = client.sync_om_c360("300814193")

    assert not result.ok
    assert client._session.calls == []  # noqa: SLF001
    assert "credentials/secrets.properties" in result.message


def test_the_password_is_never_in_a_result_message():
    password = "pw-must-not-leak"
    for client in (client_for(FakeResponse(500, "upstream exploded"), **{"servicenow.password": password}),
                   client_for(FakeResponse(401), **{"servicenow.password": password}),
                   client_for(raises=requests.ConnectionError("dns failure"),
                              **{"servicenow.password": password})):
        assert password not in client.sync_om_c360("1").message


def test_config_reports_readiness_without_echoing_the_password():
    ready = AppConfig(PROPS)
    assert ready.servicenow_configured()
    assert "secret" not in ready.servicenow_resolve_state()
    assert "someone@brightspeed.com" in ready.servicenow_resolve_state()

    unset = AppConfig({k: v for k, v in PROPS.items() if k != "servicenow.password"})
    assert not unset.servicenow_configured()
    assert "not configured" in unset.servicenow_resolve_state()
