"""ServiceNow write-back for the OM vs C360 account-status issue.

This is the only place the console changes anything outside BigQuery. Resolving an account posts to
the ``om_c360_sync`` endpoint, which pushes OM's account status into C360 — so an account that OM
calls ``Active`` while C360 still calls it ``Inactive`` ends up ``Active`` in both.

Credentials come from ``servicenow.username`` / ``servicenow.password``, which are meant to live in
the git-ignored ``credentials/secrets.properties`` (or the environment) rather than in
``application.properties``. Nothing here ever logs the password, and the ``Authorization`` header is
built per request rather than stored.
"""

from __future__ import annotations

import logging
from dataclasses import dataclass
from typing import Optional
from urllib.parse import quote

import requests

from app.config.app_config import AppConfig

log = logging.getLogger(__name__)

#: Longest response body echoed back to the operator. ServiceNow returns an HTML error page for
#: some failures, and the whole thing is neither readable nor useful in a browser toast.
MAX_DETAIL = 300


@dataclass(frozen=True)
class SyncResult:
    """The outcome of one account's write-back, shaped for display rather than for a log parser."""

    ban: str
    ok: bool
    #: HTTP status, or None when the request never got a response.
    status: Optional[int]
    message: str


class ServiceNowClient:

    def __init__(self, config: AppConfig) -> None:
        self._config = config
        self._session = requests.Session()

    def sync_om_c360(self, ban: str) -> SyncResult:
        """Pushes OM's account status into C360 for one BAN."""
        config = self._config

        if not config.servicenow_enabled:
            return SyncResult(ban, False, None,
                              "ServiceNow write-back is disabled (servicenow.enabled=false).")
        if not config.servicenow_username or not config.servicenow_password:
            return SyncResult(ban, False, None,
                              "ServiceNow credentials are not configured. Set servicenow.username "
                              "and servicenow.password in credentials/secrets.properties.")

        # The BAN goes into the path, so it is percent-encoded rather than trusted.
        url = config.servicenow_om_c360_sync_url(quote(str(ban).strip(), safe=""))

        try:
            response = self._session.post(
                url,
                auth=(config.servicenow_username, config.servicenow_password),
                headers={"Accept": "application/json"},
                timeout=config.servicenow_timeout_seconds,
            )
        except requests.Timeout:
            log.warning("ServiceNow sync for BAN %s timed out after %ss",
                        ban, config.servicenow_timeout_seconds)
            return SyncResult(ban, False, None,
                              f"ServiceNow did not respond within "
                              f"{config.servicenow_timeout_seconds}s.")
        except requests.RequestException as e:
            log.warning("ServiceNow sync for BAN %s could not be sent: %s", ban, e)
            return SyncResult(ban, False, None, f"Could not reach ServiceNow: {e}")

        if response.ok:
            log.info("ServiceNow om_c360_sync for BAN %s -> %d", ban, response.status_code)
            return SyncResult(ban, True, response.status_code,
                              "C360 status synced from OM.")

        detail = _short(response.text)
        log.warning("ServiceNow om_c360_sync for BAN %s -> %d %s",
                    ban, response.status_code, detail)

        if response.status_code in (401, 403):
            return SyncResult(ban, False, response.status_code,
                              "ServiceNow rejected the credentials (check servicenow.username / "
                              "servicenow.password).")
        if response.status_code == 404:
            return SyncResult(ban, False, response.status_code,
                              f"ServiceNow has no om_c360_sync record for BAN {ban}.")
        return SyncResult(ban, False, response.status_code,
                          f"ServiceNow returned {response.status_code}: {detail}")

    def close(self) -> None:
        self._session.close()


def _short(text: str) -> str:
    collapsed = " ".join((text or "").split())
    return collapsed[:MAX_DETAIL] + "…" if len(collapsed) > MAX_DETAIL else collapsed
