"""Immutable application configuration.

Values are resolved with the following precedence (first hit wins):

1. command-line override -- ``--bigquery.projectId=...`` (the ``-Dkey=value`` of the Java build)
2. environment variable  -- ``BIGQUERY_PROJECT_ID`` (key upper-cased, dots/dashes to underscores)
3. external file         -- ``./application.properties`` beside the working directory
4. bundled file          -- ``app/resources/application.properties`` shipped with the code

That ordering means a deployed copy never has to be edited to point at a different table.
"""

from __future__ import annotations

import os
import re
import sys
from enum import Enum
from pathlib import Path
from typing import Dict, List, Mapping, Optional, Sequence, Type, TypeVar

from app.exception.errors import ConfigurationException
from app.util.properties import load_properties

import logging

log = logging.getLogger(__name__)

# BigQuery identifiers are interpolated into SQL, so they are whitelisted, never escaped.
SAFE_IDENTIFIER = re.compile(r"^[A-Za-z_][A-Za-z0-9_-]*$")
SAFE_COLUMN = re.compile(r"^[A-Za-z_][A-Za-z0-9_]*$")

BUNDLED_DEFAULTS = Path(__file__).resolve().parent.parent / "resources" / "application.properties"

#: Optional secrets file. Lives under the git-ignored credentials/ folder so that passwords are
#: never committed alongside the settings that reference them.
SECRETS_FILE = Path("credentials") / "secrets.properties"

E = TypeVar("E", bound=Enum)


class BanMatchMode(str, Enum):
    """How a pasted BAN is compared with the column in BigQuery."""

    #: Compare the column as stored. Preserves partition/cluster pruning.
    EXACT = "EXACT"
    #: Compare ``UPPER(TRIM(CAST(col AS STRING)))``. Survives case/whitespace drift.
    NORMALIZED = "NORMALIZED"


def env_name(key: str) -> str:
    """``bigquery.banColumn`` -> ``BIGQUERY_BAN_COLUMN``."""
    out: List[str] = []
    for i, char in enumerate(key):
        if char in ".-":
            out.append("_")
        elif char.isupper() and i > 0 and key[i - 1].islower():
            out.append("_")
            out.append(char)
        else:
            out.append(char.upper())
    return "".join(out)


def _is_set(value: Optional[str]) -> bool:
    return value is not None and value.strip() != ""


class AppConfig:
    """Reads, validates and exposes every setting the application needs."""

    def __init__(self, props: Mapping[str, str], overrides: Optional[Mapping[str, str]] = None) -> None:
        self._props = dict(props)
        self._overrides = dict(overrides or {})

        # --- server ---
        self.server_host = self._str("server.host", "127.0.0.1")
        self.server_port = self._int("server.port", 8787, 1, 65535)
        self.server_threads = self._int("server.threads", 16, 1, 512)
        self.server_stop_delay_seconds = self._int("server.stopDelaySeconds", 5, 0, 300)
        self.cors_allowed_origins = self._list("cors.allowedOrigins", "*")
        self.static_dir = self._str("static.dir", "../Frontend/dist")

        # --- bigquery identity ---
        self.project_id = self._required("bigquery.projectId")
        self.dataset = self._required("bigquery.dataset")
        self.table = self._required("bigquery.table")
        self.location = self._str("bigquery.location", "US")
        self.credentials_path = self._str(
            "bigquery.credentialsPath", os.environ.get("GOOGLE_APPLICATION_CREDENTIALS", "") or "")

        # --- bigquery schema mapping ---
        self.ban_column = self._required_column("bigquery.banColumn")
        self.ban_column_type = self._str("bigquery.banColumnType", "STRING").upper()
        self.ban_match_mode = self._enum("bigquery.banMatchMode", BanMatchMode, BanMatchMode.NORMALIZED)

        # --- the three issue rules (see app.util.issue_evaluator) ---
        self.status_column = self._column("bigquery.issue.statusColumn", "Status")
        # Not a column name, so it is free text: it is compared, never interpolated into SQL. A
        # blank override falls back to the default rather than matching everything, because _raw
        # treats blank as "not set" — which is what stops an empty value silently flagging the
        # whole table as a product mismatch.
        self.status_match_value = self._str("bigquery.issue.statusMatchValue", "Match Found")
        self.fc_status_column = self._column("bigquery.issue.fcStatusColumn", "FC_Status_Clean")
        self.brim_fc_state_column = self._column("bigquery.issue.brimFcStateColumn", "Brim_FC_State")
        self.om_feature_code_column = self._column(
            "bigquery.issue.omFeatureCodeColumn", "OM_Feature_Code")
        self.brim_feature_code_column = self._column(
            "bigquery.issue.brimFeatureCodeColumn", "BRIM_Feature_Code")

        # --- account status recon (OM vs C360 vs BRIM) ---
        self.account_status_table = self._str("bigquery.accountStatusTable", "account_status")
        self.account_status_ban_column = self._column(
            "bigquery.accountStatus.banColumn", "Billing_Account_Number")
        self.account_status_om_column = self._column(
            "bigquery.accountStatus.omColumn", "OM_Account_Status")
        self.account_status_c360_column = self._column(
            "bigquery.accountStatus.c360Column", "C360_Account_Status")
        self.account_status_brim_column = self._column(
            "bigquery.accountStatus.brimColumn", "BRIM_Account_Status")

        # --- ServiceNow write-back (the only resolvable issue) ---
        self.servicenow_enabled = self._bool("servicenow.enabled", True)
        self.servicenow_base_url = self._str(
            "servicenow.baseUrl", "https://brightspeedtsmnonprod1.service-now.com").rstrip("/")
        self.servicenow_om_c360_sync_path = self._str(
            "servicenow.omC360SyncPath", "/api/fobr/data_recon/om_c360_sync/{ban}")
        self.servicenow_username = self._str("servicenow.username", "")
        self.servicenow_password = self._str("servicenow.password", "")
        self.servicenow_timeout_seconds = self._int("servicenow.timeoutSeconds", 30, 1, 300)

        # --- query execution ---
        self.max_bans = self._int("query.maxBans", 1000, 1, 100_000)
        self.max_rows = self._int("query.maxRows", 10_000, 1, 1_000_000)
        self.query_timeout_ms = self._int("query.timeoutSeconds", 120, 1, 3600) * 1000
        self.verify_on_startup = self._bool("bigquery.verifyOnStartup", True)

        self._validate_identifiers()

    # ------------------------------------------------------------------ loading

    @classmethod
    def load(cls, overrides: Optional[Mapping[str, str]] = None) -> "AppConfig":
        """Loads configuration from all sources and validates it."""
        overrides = dict(overrides or {})
        merged: Dict[str, str] = {}

        # 4. bundled defaults
        if BUNDLED_DEFAULTS.is_file():
            merged.update(load_properties(BUNDLED_DEFAULTS))
            log.debug("Loaded bundled defaults from %s", BUNDLED_DEFAULTS)
        else:
            log.warning("Bundled defaults not found at %s", BUNDLED_DEFAULTS)

        # 3. external file next to the working directory (overrides the bundled defaults)
        external = Path(overrides.get("config.file")
                        or os.environ.get("CONFIG_FILE")
                        or "application.properties")
        if external.is_file():
            merged.update(load_properties(external))
            log.info("Loaded configuration overrides from %s", external.resolve())
        else:
            log.info("No external %s found; using bundled defaults plus environment",
                     external.resolve())

        # 2b. secrets, kept in the git-ignored credentials/ folder so passwords never reach a
        # commit. Environment variables and --key=value still win over it.
        secrets = Path(overrides.get("secrets.file")
                       or os.environ.get("SECRETS_FILE")
                       or SECRETS_FILE)
        if secrets.is_file():
            merged.update(load_properties(secrets))
            log.info("Loaded secrets from %s", secrets.resolve())

        return cls(merged, overrides)

    @staticmethod
    def parse_cli_overrides(argv: Optional[Sequence[str]] = None) -> Dict[str, str]:
        """Turns ``--bigquery.projectId=x`` / ``-Dbigquery.projectId=x`` arguments into a dict.

        This is the Python stand-in for the JVM system properties the Spring Boot build accepted,
        so every command line documented for the old backend keeps working.
        """
        overrides: Dict[str, str] = {}
        for arg in (argv if argv is not None else sys.argv[1:]):
            if arg.startswith("--"):
                body = arg[2:]
            elif arg.startswith("-D"):
                body = arg[2:]
            else:
                continue
            if "=" in body:
                key, value = body.split("=", 1)
                overrides[key.strip()] = value.strip()
        return overrides

    # ------------------------------------------------------------------ lookup

    def _raw(self, key: str) -> Optional[str]:
        override = self._overrides.get(key)
        if _is_set(override):
            return override.strip()
        env = os.environ.get(env_name(key))
        if _is_set(env):
            return env.strip()
        from_file = self._props.get(key)
        return from_file.strip() if _is_set(from_file) else None

    def _str(self, key: str, fallback: str) -> str:
        value = self._raw(key)
        return fallback if value is None else value

    def _required(self, key: str) -> str:
        value = self._raw(key)
        if value is None:
            raise ConfigurationException(
                f"Missing required setting '{key}'. Set it in application.properties, "
                f"or pass --{key}=<value>, or export {env_name(key)}=<value>.")
        return value

    def _required_column(self, key: str) -> str:
        return self._check_column(key, self._required(key))

    def _column(self, key: str, fallback: str) -> str:
        """Like :meth:`_required_column` but with a default, for settings that ship a working value."""
        return self._check_column(key, self._str(key, fallback))

    @staticmethod
    def _check_column(key: str, value: str) -> str:
        if not SAFE_COLUMN.match(value):
            raise ConfigurationException(
                f"Setting '{key}' must be a plain BigQuery column name matching "
                f"[A-Za-z_][A-Za-z0-9_]* but was '{value}'.")
        return value

    def _int(self, key: str, fallback: int, minimum: int, maximum: int) -> int:
        value = self._raw(key)
        if value is None:
            return fallback
        try:
            parsed = int(value)
        except ValueError:
            raise ConfigurationException(
                f"Setting '{key}' must be an integer but was '{value}'.") from None
        if parsed < minimum or parsed > maximum:
            raise ConfigurationException(
                f"Setting '{key}' must be between {minimum} and {maximum} but was {parsed}.")
        return parsed

    def _bool(self, key: str, fallback: bool) -> bool:
        value = self._raw(key)
        # Matches Java's Boolean.parseBoolean: only "true" (any case) is true.
        return fallback if value is None else value.strip().lower() == "true"

    def _enum(self, key: str, enum_type: Type[E], fallback: E) -> E:
        value = self._raw(key)
        if value is None:
            return fallback
        try:
            return enum_type[value.strip().upper()]
        except KeyError:
            allowed = ", ".join(member.name for member in enum_type)
            raise ConfigurationException(
                f"Setting '{key}' must be one of [{allowed}] but was '{value}'.") from None

    def _list(self, key: str, fallback: str) -> List[str]:
        value = self._str(key, fallback)
        return [part.strip() for part in value.split(",") if part.strip()]

    # ------------------------------------------------------------------ validation

    def _validate_identifiers(self) -> None:
        self._check_identifier("bigquery.projectId", self.project_id)
        self._check_identifier("bigquery.dataset", self.dataset)
        self._check_identifier("bigquery.table", self.table)
        if self.account_status_table.strip():
            self._check_identifier("bigquery.accountStatusTable", self.account_status_table)
        if not SAFE_IDENTIFIER.match(self.location):
            raise ConfigurationException(
                f"bigquery.location '{self.location}' is not a valid region name.")

    @staticmethod
    def _check_identifier(key: str, value: str) -> None:
        # Project ids legitimately contain dots (domain-scoped) and dashes.
        for segment in value.split("."):
            if not SAFE_IDENTIFIER.match(segment):
                raise ConfigurationException(
                    f"Setting '{key}' contains characters that are not valid in a BigQuery "
                    f"identifier: '{value}'.")

    # ------------------------------------------------------------------ derived

    def qualified_table(self) -> str:
        """Fully-qualified, back-tick quoted table reference for use inside SQL."""
        return f"`{self.project_id}.{self.dataset}.{self.table}`"

    def qualified_account_status_table(self) -> str:
        """Fully-qualified, back-tick quoted account-status table reference for use inside SQL."""
        return f"`{self.project_id}.{self.dataset}.{self.account_status_table}`"

    def target_table(self) -> str:
        """Unquoted ``project.dataset.table``, for messages and the health endpoint."""
        return f"{self.project_id}.{self.dataset}.{self.table}"

    def servicenow_configured(self) -> bool:
        """True when a resolve request could actually reach ServiceNow."""
        return bool(self.servicenow_enabled
                    and self.servicenow_base_url
                    and self.servicenow_username
                    and self.servicenow_password)

    def servicenow_om_c360_sync_url(self, ban: str) -> str:
        """The write-back endpoint for one account. The BAN is path-encoded by the caller."""
        return self.servicenow_base_url + self.servicenow_om_c360_sync_path.replace("{ban}", ban)

    def servicenow_resolve_state(self) -> str:
        """One line for the boot banner and /health. Never includes the password."""
        if not self.servicenow_enabled:
            return "<disabled> (servicenow.enabled=false)"
        if not self.servicenow_username or not self.servicenow_password:
            return ("<not configured> (set servicenow.username / servicenow.password in "
                    "credentials/secrets.properties)")
        return f"{self.servicenow_base_url} as {self.servicenow_username}"

    def describe(self) -> str:
        """One-line-per-setting summary written to the log at boot. Never includes credentials."""
        return "\n".join([
            f"server        : http://{self.server_host}:{self.server_port}",
            f"table         : {self.target_table()}",
            f"location      : {self.location}",
            f"credentials   : {self.credentials_path or '<none configured>'}",
            f"ban column    : {self.ban_column} ({self.ban_column_type}, "
            f"match={self.ban_match_mode.name})",
            f"issue rule 1  : {self.status_column} is not \"{self.status_match_value}\"",
            f"issue rule 2  : {self.fc_status_column} != {self.brim_fc_state_column}",
            f"issue rule 3  : {self.om_feature_code_column} != {self.brim_feature_code_column}",
            f"status table  : {self.account_status_table or '<disabled>'} "
            f"({self.account_status_om_column} vs {self.account_status_c360_column})",
            f"servicenow    : {self.servicenow_resolve_state()}",
            f"limits        : maxBans={self.max_bans} maxRows={self.max_rows} "
            f"timeout={self.query_timeout_ms // 1000}s",
            f"static dir    : {self.static_dir}",
        ])
