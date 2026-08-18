"""``GET /health`` -- confirms the process is up and echoes the active BigQuery wiring, which is
usually the fastest way to diagnose "why is it returning nothing?"."""

from __future__ import annotations

import platform
from typing import Any, Dict

from fastapi import APIRouter, Depends

from app.config.app_config import AppConfig
from app.config.container import get_config, get_service, get_startup_check
from app.config.startup_check import BigQueryStartupCheck
from app.service.reconciliation import ReconciliationService

router = APIRouter(tags=["Health"])


@router.get(
    "/health",
    summary="Health check",
    description="Confirms the process is up, reports BigQuery connectivity from the startup probe, "
                "and echoes the active table, BAN column and issue rules.",
)
@router.get("/api/health", include_in_schema=False)
async def health(
    config: AppConfig = Depends(get_config),
    service: ReconciliationService = Depends(get_service),
    startup_check: BigQueryStartupCheck = Depends(get_startup_check),
) -> Dict[str, Any]:
    return {
        "status": "UP",
        "uptimeSeconds": startup_check.uptime_seconds(),
        "bigQuery": startup_check.bigquery_status,
        "table": config.target_table(),
        "location": config.location,
        "banColumn": config.ban_column,
        "banMatchMode": config.ban_match_mode.name,
        # The three rules, spelled out in terms of this table's real columns: the fastest way to
        # tell "the rules are wired to the wrong columns" from "the data really is clean".
        "issueRules": service.issue_rules(),
        "accountStatusRule": f"{config.account_status_om_column} != "
                             f"{config.account_status_c360_column} (case-insensitive)",
        # Whether Resolve will work, without ever echoing the password.
        "serviceNow": config.servicenow_resolve_state(),
        "pythonVersion": platform.python_version(),
    }
