"""Exception hierarchy. Every failure that should reach the HTTP client as a structured JSON body
rather than a traceback derives from :class:`ApiException`."""

from __future__ import annotations

from typing import Optional


class ApiException(Exception):
    """Base type for every failure reported to the caller as JSON.

    :param status_code: the HTTP status to answer with
    :param code: stable machine-readable code (``INVALID_REQUEST``, ``BIGQUERY_ERROR``, ...)
    :param message: text written for a human operator, shown by the frontend verbatim
    :param cause: the underlying exception, surfaced in the response's ``detail`` field
    """

    def __init__(self, status_code: int, code: str, message: str,
                 cause: Optional[BaseException] = None) -> None:
        super().__init__(message)
        self.status_code = status_code
        self.code = code
        self.message = message
        self.cause = cause


class ConfigurationException(ApiException):
    """The application is wired up incorrectly (missing project id, wrong column name, unreadable
    key file). Surfaced as HTTP 500 because the operator, not the caller, has to fix it."""

    def __init__(self, message: str, cause: Optional[BaseException] = None) -> None:
        super().__init__(500, "CONFIGURATION_ERROR", message, cause)


class DataAccessException(ApiException):
    """BigQuery rejected, failed, or timed out on the query. Maps to HTTP 502."""

    def __init__(self, message: str, cause: Optional[BaseException] = None) -> None:
        super().__init__(502, "BIGQUERY_ERROR", message, cause)


class ValidationException(ApiException):
    """The caller sent something we cannot act on. Maps to HTTP 400."""

    def __init__(self, message: str) -> None:
        super().__init__(400, "INVALID_REQUEST", message)
