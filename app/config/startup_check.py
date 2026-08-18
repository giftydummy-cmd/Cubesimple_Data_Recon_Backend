"""Runs one trivial query at startup so credential, project and region mistakes surface at boot
rather than on the operator's first click.

A failure here is logged but not fatal: the server still comes up so ``/health`` can report what is
wrong.
"""

from __future__ import annotations

import logging
from datetime import datetime, timezone

from app.config.app_config import AppConfig
from app.repository.bigquery_repository import BigQueryRepository

log = logging.getLogger(__name__)


class BigQueryStartupCheck:

    def __init__(self, config: AppConfig, repository: BigQueryRepository) -> None:
        self.started_at = datetime.now(timezone.utc)
        self.bigquery_status = self._verify(config, repository)

    @staticmethod
    def _verify(config: AppConfig, repository: BigQueryRepository) -> str:
        if not config.verify_on_startup:
            return "NOT_VERIFIED (bigquery.verifyOnStartup=false)"
        try:
            repository.verify_connectivity()
            return "CONNECTED"
        except Exception as e:  # noqa: BLE001 - a bad warehouse must not stop the process booting
            log.error("BigQuery connectivity check FAILED. The API will keep returning this error "
                      "until it is fixed:\n  %s", e)
            return f"UNAVAILABLE: {e}"

    def uptime_seconds(self) -> int:
        return int((datetime.now(timezone.utc) - self.started_at).total_seconds())
