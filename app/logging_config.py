"""Logging setup, replacing ``logback-spring.xml``.

Console plus a day-rolling file in ``logs/``, keeping 14 days, with the Google SDK turned down to
WARN because at INFO it drowns out our own request log.
"""

from __future__ import annotations

import logging
import logging.config
from pathlib import Path

LOG_DIR = Path("logs")
LOG_FILE = LOG_DIR / "data-recon-backend.log"

CONSOLE_FORMAT = "%(asctime)s.%(msecs)03d %(levelname)-5s %(name)-28s : %(message)s"
FILE_FORMAT = "%(asctime)s.%(msecs)03d [%(threadName)s] %(levelname)-5s %(name)-40s : %(message)s"


def configure(level: str = "INFO") -> None:
    LOG_DIR.mkdir(parents=True, exist_ok=True)

    logging.config.dictConfig({
        "version": 1,
        "disable_existing_loggers": False,
        "formatters": {
            "console": {"format": CONSOLE_FORMAT, "datefmt": "%H:%M:%S"},
            "file": {"format": FILE_FORMAT, "datefmt": "%Y-%m-%d %H:%M:%S"},
        },
        "handlers": {
            "console": {
                "class": "logging.StreamHandler",
                "formatter": "console",
                "stream": "ext://sys.stdout",
            },
            "file": {
                "class": "logging.handlers.TimedRotatingFileHandler",
                "formatter": "file",
                "filename": str(LOG_FILE),
                "when": "midnight",
                "backupCount": 14,
                "encoding": "utf-8",
                "delay": True,
            },
        },
        "loggers": {
            # The Google SDK is very chatty at INFO; it drowns out our own request log.
            "google": {"level": "WARNING"},
            "google.auth": {"level": "WARNING"},
            "grpc": {"level": "WARNING"},
            "urllib3": {"level": "WARNING"},
            # Our own one-line access log is emitted by app.main, so uvicorn's is redundant.
            "uvicorn.access": {"level": "WARNING"},
            "app": {"level": level},
        },
        "root": {"level": level, "handlers": ["console", "file"]},
    })
