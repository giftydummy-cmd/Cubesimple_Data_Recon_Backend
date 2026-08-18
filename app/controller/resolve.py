"""``POST /api/resolve`` -- the console's only write.

Request: ``{"bans":["300814193","501611807"]}``
Response: :class:`~app.dto.schemas.ResolveResponse`, one entry per account.

Only the OM vs C360 account-status issue can be resolved, so the body carries no issue code. Each
BAN is pushed through ServiceNow's ``om_c360_sync``, which copies OM's account status into C360.

Partial success is normal and is reported as 200 with per-account results — one account 404ing in
ServiceNow is not a reason to fail the other nine.
"""

from __future__ import annotations

from fastapi import APIRouter, Depends, Request
from starlette.concurrency import run_in_threadpool

from app.config.container import get_service
from app.dto.schemas import ResolveRequest, ResolveResponse
from app.service.reconciliation import ReconciliationService
from app.util import json_util

router = APIRouter(prefix="/api", tags=["Reconciliation"])

_REQUEST_BODY_DOC = {
    "requestBody": {
        "required": True,
        "content": {
            "application/json": {
                "schema": {"$ref": "#/components/schemas/ResolveRequest"},
                "examples": {"two accounts": {"value": {"bans": ["300814193", "501611807"]}}},
            }
        },
    }
}


@router.post(
    "/resolve",
    response_model=ResolveResponse,
    summary="Sync OM's account status into C360 via ServiceNow",
    description="Resolves the OM vs C360 account status mismatch for each BAN by calling "
                "ServiceNow's om_c360_sync endpoint. Partial success is reported per account "
                "rather than failing the whole batch.",
    responses={
        200: {"description": "Per-account outcome; check each result's ok flag"},
        400: {"description": "Invalid request (empty body, malformed JSON, no BANs, too many)"},
        500: {"description": "ServiceNow is not configured on this server"},
    },
    openapi_extra=_REQUEST_BODY_DOC,
)
async def resolve(
    request: Request,
    service: ReconciliationService = Depends(get_service),
) -> ResolveResponse:
    body = await request.body()
    parsed = json_util.parse(body, ResolveRequest)
    # requests is synchronous, so the calls go to the threadpool rather than blocking the loop.
    return await run_in_threadpool(service.resolve, parsed.bans)
