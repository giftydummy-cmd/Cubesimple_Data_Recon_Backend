"""Builds the single BigQuery client the application uses.

Authentication is via a service-account JSON key file. The path comes from
``bigquery.credentialsPath``, falling back to the standard ``GOOGLE_APPLICATION_CREDENTIALS``
environment variable.
"""

from __future__ import annotations

import json
import logging
import os
from pathlib import Path

from google.api_core.client_options import ClientOptions
from google.cloud import bigquery
from google.oauth2 import service_account

from app.config.app_config import AppConfig
from app.exception.errors import ConfigurationException

log = logging.getLogger(__name__)

#: Minimum scope needed to run jobs and read table data.
SCOPES = ["https://www.googleapis.com/auth/bigquery"]

_MISSING_KEY_MESSAGE = (
    "No service-account key configured. Set 'bigquery.credentialsPath' in application.properties "
    "to the absolute path of your JSON key file, or export GOOGLE_APPLICATION_CREDENTIALS=<path>. "
    "The key needs roles/bigquery.dataViewer on the dataset and roles/bigquery.jobUser on the "
    "project.")


def create_client(config: AppConfig) -> bigquery.Client:
    """Creates the BigQuery client for the configured project, region and service account."""
    credentials = _load_credentials(config.credentials_path)

    client = bigquery.Client(
        project=config.project_id,
        credentials=credentials,
        location=config.location,
        client_options=ClientOptions(),
    )

    log.info("BigQuery client initialised for project '%s' in location '%s'",
             config.project_id, config.location)
    return client


def _load_credentials(credentials_path: str) -> service_account.Credentials:
    if not credentials_path or not credentials_path.strip():
        raise ConfigurationException(_MISSING_KEY_MESSAGE)

    path = Path(credentials_path).expanduser()
    if not path.is_file():
        raise ConfigurationException(
            f"Service-account key file not found at '{path.resolve()}'. "
            f"Check 'bigquery.credentialsPath'.")
    if not os.access(path, os.R_OK):
        raise ConfigurationException(
            f"Service-account key file at '{path.resolve()}' is not readable by this process.")

    try:
        credentials = service_account.Credentials.from_service_account_file(
            str(path), scopes=SCOPES)
    except (ValueError, json.JSONDecodeError) as e:
        raise ConfigurationException(
            f"Could not parse the service-account key at '{path.resolve()}'. Expected a JSON key "
            f"downloaded from the Google Cloud console (type: service_account).", e) from e

    log.info("Authenticating to BigQuery as service account '%s'", credentials.service_account_email)
    return credentials
