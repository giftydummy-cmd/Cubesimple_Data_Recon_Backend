"""The single place where an exception becomes an HTTP status plus a JSON
:class:`~app.dto.schemas.ErrorResponse`, with the same status codes, error codes, messages and
logging policy the Spring ``@RestControllerAdvice`` had."""

from __future__ import annotations

import logging

from fastapi import FastAPI, Request
from fastapi.responses import JSONResponse
from starlette.exceptions import HTTPException as StarletteHTTPException

from app.dto.schemas import ErrorResponse
from app.exception.errors import ApiException

log = logging.getLogger(__name__)


def register(app: FastAPI) -> None:
    app.add_exception_handler(ApiException, _handle_api_exception)
    app.add_exception_handler(StarletteHTTPException, _handle_http_exception)
    app.add_exception_handler(Exception, _handle_unexpected)


def _json(status_code: int, body: ErrorResponse, headers: dict | None = None) -> JSONResponse:
    # exclude_none reproduces Jackson's @JsonInclude(NON_NULL): no "detail": null in the payload.
    return JSONResponse(status_code=status_code,
                        content=body.model_dump(exclude_none=True),
                        headers=headers)


async def _handle_api_exception(request: Request, exc: Exception) -> JSONResponse:
    assert isinstance(exc, ApiException)
    # 5xx is our fault and deserves a traceback; 4xx is the caller's and does not.
    if exc.status_code >= 500:
        log.error("%s %s failed: %s", request.method, request.url.path, exc.message, exc_info=exc)
    else:
        log.warning("%s %s rejected: %s", request.method, request.url.path, exc.message)

    return _json(exc.status_code,
                 ErrorResponse(error=exc.message, code=exc.code, detail=_root_cause_of(exc)))


async def _handle_http_exception(request: Request, exc: Exception) -> JSONResponse:
    assert isinstance(exc, StarletteHTTPException)
    headers = dict(exc.headers or {})

    if exc.status_code == 405:
        allowed = headers.get("Allow", "")
        return _json(405, ErrorResponse(
            error=f"{request.method} is not supported on {request.url.path}."
                  + (f" Use {' or '.join(part.strip() for part in allowed.split(','))}."
                     if allowed else ""),
            code="METHOD_NOT_ALLOWED"), headers)

    if exc.status_code == 404:
        return _json(404, ErrorResponse(
            error=f"No resource at {request.url.path}.", code="NOT_FOUND"))

    return _json(exc.status_code,
                 ErrorResponse(error=str(exc.detail), code="HTTP_ERROR"), headers or None)


async def _handle_unexpected(request: Request, exc: Exception) -> JSONResponse:
    log.error("%s %s failed unexpectedly", request.method, request.url.path, exc_info=exc)
    return _json(500, ErrorResponse(
        error=f"The backend hit an unexpected error: {exc}", code="INTERNAL_ERROR"))


def _root_cause_of(exc: ApiException) -> str | None:
    cause = exc.cause
    if cause is None:
        return None
    while getattr(cause, "__cause__", None) is not None and cause.__cause__ is not cause:
        cause = cause.__cause__
    return f"{type(cause).__name__}: {cause}"
