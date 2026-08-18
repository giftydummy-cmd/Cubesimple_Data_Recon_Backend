"""The object graph Spring used to wire, built explicitly.

One instance is created during application startup and stashed on ``app.state``; the ``Depends``
helpers in :mod:`app.controller` read it from the request. Construction order matters and is the
same as it was: config, then client, then repository, then service, then the startup probe.
"""

from __future__ import annotations

import logging

from fastapi import Request

from app.config.app_config import AppConfig
from app.config.bigquery_client import create_client
from app.config.startup_check import BigQueryStartupCheck
from app.integration.servicenow import ServiceNowClient
from app.repository.bigquery_repository import BigQueryRepository
from app.service.reconciliation import ReconciliationService

log = logging.getLogger(__name__)


class Container:

    def __init__(self, config: AppConfig) -> None:
        self.config = config
        self.client = create_client(config)
        self.repository = BigQueryRepository(self.client, config)
        self.servicenow = ServiceNowClient(config)
        self.service = ReconciliationService(self.repository, config, self.servicenow)
        self.startup_check = BigQueryStartupCheck(config, self.repository)

    @classmethod
    def build(cls, config: AppConfig) -> "Container":
        log.info("Data Recon backend starting\n%s", config.describe())
        return cls(config)

    def close(self) -> None:
        for name, closeable in (("BigQuery client", self.client),
                                ("ServiceNow client", self.servicenow)):
            try:
                closeable.close()
            except Exception:  # noqa: BLE001 - shutdown must not raise
                log.debug("%s did not close cleanly", name, exc_info=True)


def container_of(request: Request) -> Container:
    return request.app.state.container


def get_config(request: Request) -> AppConfig:
    return container_of(request).config


def get_service(request: Request) -> ReconciliationService:
    return container_of(request).service


def get_startup_check(request: Request) -> BigQueryStartupCheck:
    return container_of(request).startup_check
