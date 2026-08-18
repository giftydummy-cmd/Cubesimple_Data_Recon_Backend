"""``POST /api/check-bans`` -- the one endpoint the UI needs.

Request: ``{"bans":["BAN001","BAN002"]}``
Response: :class:`~app.dto.schemas.CheckBansResponse`, whose ``data`` array holds discrepancies only.

The body is taken as raw bytes and parsed through :mod:`app.util.json_util` so an empty or malformed
body produces the exact same 400 messages the Spring Boot backend did, rather than FastAPI's
default 422.
"""

from __future__ import annotations

from fastapi import APIRouter, Depends, Request
from starlette.concurrency import run_in_threadpool

from app.config.container import get_service
from app.dto.schemas import CheckBansRequest, CheckBansResponse
from app.service.reconciliation import ReconciliationService
from app.util import json_util

router = APIRouter(prefix="/api", tags=["Reconciliation"])

_REQUEST_BODY_DOC = {
    "requestBody": {
        "required": True,
        "content": {
            "application/json": {
                "schema": {"$ref": "#/components/schemas/CheckBansRequest"},
                "examples": {"two accounts": {"value": {"bans": ["BAN001", "BAN002"]}}},
            }
        },
    }
}


@router.post(
    "/check-bans",
    response_model=CheckBansResponse,
    summary="Check BANs for reconciliation discrepancies",
    description="Runs the three reconciliation rules over every matching row and returns only the "
                "rows that raised at least one, grouped by issue. Rows where all three rules pass "
                "are counted in cleanRows and never returned.",
    responses={
        200: {"description": "Reconciliation result (discrepancies only)"},
        400: {"description": "Invalid request (empty body, malformed JSON, no BANs, too many BANs)"},
        500: {"description": "Configuration error (wrong column names, bad credentials)"},
        502: {"description": "BigQuery rejected, failed, or timed out on the query"},
    },
    openapi_extra=_REQUEST_BODY_DOC,
)
async def check_bans(
    request: Request,
    service: ReconciliationService = Depends(get_service),
) -> CheckBansResponse:
    body = await request.body()
    parsed = json_util.parse(body, CheckBansRequest)
    # The reconciliation call is blocking (the BigQuery client is synchronous), so it goes to the
    # threadpool instead of stalling the event loop for the duration of the query.
    return await run_in_threadpool(service.check, parsed.bans)
