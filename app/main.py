"""Application entry point: builds the FastAPI app and everything the web layer needs.

This is the ``DataReconApplication`` + ``WebConfig`` + ``RequestLoggingFilter`` + ``OpenApiConfig``
of the Spring Boot version, in one place:

* the object graph is built once during startup and torn down on shutdown;
* CORS is driven by ``cors.allowedOrigins`` exactly as before (default ``*``);
* the built frontend is served from ``static.dir`` with a single-page-app fallback to
  ``index.html``, only when the directory exists;
* API requests get the one-line access log and the ``Cache-Control: no-store`` header.
"""

from __future__ import annotations

import logging
import time
from contextlib import asynccontextmanager
from pathlib import Path
from typing import Optional

from fastapi import FastAPI, Request
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import FileResponse, RedirectResponse, Response
from starlette.exceptions import HTTPException
from starlette.staticfiles import StaticFiles

from app.config.app_config import AppConfig
from app.config.container import Container
from app.controller import ban_check, health, resolve
from app.exception import handlers

log = logging.getLogger(__name__)

#: Paths that get the access log and the no-store header, as in the old RequestLoggingFilter.
API_PATHS = {"/check-bans", "/api/check-bans", "/api/resolve", "/health", "/api/health"}


class SpaFallback:
    """Serves the frontend build for any request the API did not claim.

    Installed as the router's *default* handler rather than mounted at ``/``. A mount would match
    every path and so would win over the API routes, turning ``GET /api/check-bans`` into an HTML
    page instead of the JSON 405 the Spring version returned. As a default it only runs once
    routing has genuinely found nothing, which is the same precedence Spring MVC gave its resource
    handler.

    Unknown paths render ``index.html`` so client-side routes survive a page reload -- except under
    ``/api``, where an HTML body would be useless to the caller and a JSON 404 is correct.
    """

    def __init__(self, directory: Path) -> None:
        self._static = StaticFiles(directory=str(directory), html=True)
        self._index = directory / "index.html"

    async def __call__(self, scope, receive, send) -> None:
        path = scope.get("path", "")
        if _is_api_path(path):
            raise HTTPException(status_code=404, detail=f"No resource at {path}.")
        try:
            await self._static(scope, receive, send)
        except HTTPException as e:
            if e.status_code != 404 or not self._index.is_file():
                raise
            await FileResponse(self._index)(scope, receive, send)


def _is_api_path(path: str) -> bool:
    return path.startswith("/api") or path in API_PATHS


def create_app(config: Optional[AppConfig] = None) -> FastAPI:
    """Builds the application.

    ``config`` is injectable so tests can supply their own. When it is omitted the configuration is
    read here, because CORS origins and the static directory have to be known before the middleware
    stack and routing table are frozen. A configuration failure at this point is deliberately not
    fatal: the app is still built, and startup re-reads the configuration and reports the error
    properly instead of dying with an import-time traceback.
    """
    resolved = config or _try_load_config()

    @asynccontextmanager
    async def lifespan(application: FastAPI):
        # Re-read only if the eager attempt failed, so a broken config still produces a clean error.
        startup_config = resolved or AppConfig.load(AppConfig.parse_cli_overrides())
        application.state.config = startup_config
        application.state.container = Container.build(startup_config)
        _log_ready_banner(startup_config)
        try:
            yield
        finally:
            application.state.container.close()

    app = FastAPI(
        title="Data Recon Backend API",
        version="1.0.0",
        description="BigQuery reconciliation API. Checks BANs against the configured table and "
                    "returns only the rows that raised one of the three reconciliation issues.",
        lifespan=lifespan,
    )

    app.add_middleware(
        CORSMiddleware,
        allow_origins=resolved.cors_allowed_origins if resolved else ["*"],
        allow_methods=["GET", "POST", "OPTIONS"],
        allow_headers=["Content-Type", "Accept"],
        max_age=600,
    )
    app.middleware("http")(_log_api_requests)

    handlers.register(app)
    app.include_router(ban_check.router)
    app.include_router(resolve.router)
    app.include_router(health.router)

    # The Spring build served Swagger at /swagger-ui.html; FastAPI serves it at /docs.
    @app.get("/swagger-ui.html", include_in_schema=False)
    async def swagger_ui_redirect() -> RedirectResponse:
        return RedirectResponse("/docs")

    if resolved:
        _mount_frontend(app, resolved)
    return app


def _try_load_config() -> Optional[AppConfig]:
    try:
        return AppConfig.load(AppConfig.parse_cli_overrides())
    except Exception:  # noqa: BLE001 - startup will surface the real configuration error
        log.debug("Configuration could not be read while building the app; deferring to startup",
                  exc_info=True)
        return None


async def _log_api_requests(request: Request, call_next):
    """The one-line access log (``POST /api/check-bans -> 200 (312 ms)``) plus ``no-store``."""
    if request.url.path not in API_PATHS:
        return await call_next(request)

    started = time.perf_counter()
    response: Response = await call_next(request)
    response.headers["Cache-Control"] = "no-store"
    elapsed_ms = int((time.perf_counter() - started) * 1000)
    log.info("%s %s -> %d (%d ms)", request.method, request.url.path,
             response.status_code, elapsed_ms)
    return response


def _mount_frontend(app: FastAPI, config: AppConfig) -> None:
    static_root = Path(config.static_dir).resolve()
    if not static_root.is_dir():
        log.info("No frontend build at %s — API-only mode (use the Vite dev server at :5173)",
                 static_root)
        return

    log.info("Serving the frontend build from %s", static_root)
    # Leaving Starlette's own default in place when there is no build keeps unknown paths a JSON 404.
    app.router.default = SpaFallback(static_root)


def _log_ready_banner(config: AppConfig) -> None:
    # Plain ASCII: the Windows console default code page mangles box-drawing characters.
    log.info(
        "\n"
        "============================================================\n"
        " Data Recon backend is ready\n"
        "   POST  http://%s:%d/api/check-bans\n"
        "   GET   http://%s:%d/health\n"
        "   DOCS  http://%s:%d/docs\n"
        "============================================================",
        config.server_host, config.server_port,
        config.server_host, config.server_port,
        config.server_host, config.server_port)


#: Module-level app so ``uvicorn app.main:app`` works.
app = create_app()
