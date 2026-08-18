"""All BigQuery access lives here. Nothing above this layer knows about jobs, schemas or SQL.

The BAN list is always passed as a named ARRAY parameter and expanded with ``UNNEST``, never
string-concatenated, so a BAN containing a quote cannot alter the statement.
"""

from __future__ import annotations

import logging
import time
import uuid
from typing import Any, Dict, List, Sequence

from google.api_core import exceptions as gexc
from google.cloud import bigquery

from app.config.app_config import AppConfig, BanMatchMode
from app.exception.errors import DataAccessException
from app.model.domain import QueryOutcome
from app.util import row_mapper

log = logging.getLogger(__name__)


class BigQueryRepository:

    def __init__(self, client: bigquery.Client, config: AppConfig) -> None:
        self._client = client
        self._config = config

    # ------------------------------------------------------------------ queries

    def fetch_by_bans(self, bans: Sequence[str]) -> QueryOutcome:
        """Fetches every row whose BAN column matches one of ``bans``.

        :param bans: already trimmed, de-duplicated and (when match mode is NORMALIZED) upper-cased
        """
        sql = self.build_select_by_bans()
        params = [bigquery.ArrayQueryParameter("bans", "STRING", list(bans))]

        log.debug("Querying %s for %d BAN(s)", self._config.qualified_table(), len(bans))
        return self._execute(sql, params)

    def fetch_account_status_by_bans(self, bans: Sequence[str]) -> QueryOutcome:
        """Fetches account-status rows (OM vs C360 vs BRIM) for the requested BANs from the separate
        account-status table. Same parameterisation and match-mode rules as :meth:`fetch_by_bans`."""
        column = f"`{self._config.account_status_ban_column}`"
        if self._config.ban_match_mode is BanMatchMode.EXACT:
            predicate = f"CAST({column} AS STRING)"
        else:
            predicate = f"UPPER(TRIM(CAST({column} AS STRING)))"

        sql = (f"SELECT *\n"
               f"FROM {self._config.qualified_account_status_table()}\n"
               f"WHERE {predicate} IN UNNEST(@bans)")
        params = [bigquery.ArrayQueryParameter("bans", "STRING", list(bans))]

        log.debug("Querying %s for %d BAN(s)",
                  self._config.qualified_account_status_table(), len(bans))
        return self._execute(sql, params)

    def verify_connectivity(self) -> None:
        """Cheap round-trip used at boot to prove credentials, project and region all work."""
        sql = f"SELECT COUNT(*) AS row_count FROM {self._config.qualified_table()}"
        outcome = self._execute(sql, [])
        count = "?" if not outcome.rows else outcome.rows[0].get("row_count")
        log.info("Connectivity check passed: %s holds %s row(s)",
                 self._config.qualified_table(), count)

    def build_select_by_bans(self) -> str:
        """Builds the reconciliation SELECT.

        Identifiers come from configuration that was whitelisted against ``[A-Za-z_][A-Za-z0-9_]*``
        at startup, so back-tick quoting here is safe.
        """
        column = f"`{self._config.ban_column}`"
        if self._config.ban_match_mode is BanMatchMode.EXACT:
            # Compared as stored: keeps partition and cluster pruning intact on large tables.
            predicate = column if self._config.ban_column_type == "STRING" \
                else f"CAST({column} AS STRING)"
        else:
            # Survives case and whitespace drift between the pasted list and the warehouse.
            predicate = f"UPPER(TRIM(CAST({column} AS STRING)))"

        return (f"SELECT *\n"
                f"FROM {self._config.qualified_table()}\n"
                f"WHERE {predicate} IN UNNEST(@bans)")

    # ------------------------------------------------------------------ execution

    def _execute(self, sql: str, named_parameters: List[bigquery.ArrayQueryParameter]) -> QueryOutcome:
        started = time.perf_counter()

        job_config = bigquery.QueryJobConfig(
            use_legacy_sql=False,
            query_parameters=named_parameters,
            job_timeout_ms=self._config.query_timeout_ms,
        )
        job_id = f"data-recon-{uuid.uuid4()}"

        try:
            job = self._client.query(
                sql,
                job_config=job_config,
                job_id=job_id,
                location=self._config.location,
                # A fixed job id cannot be reused, so the client's automatic job-level retry has to
                # be off. Transient API errors are still retried at the request level.
                job_retry=None,
            )
            result = job.result(timeout=self._config.query_timeout_ms / 1000.0)

            schema = list(result.schema)
            columns = row_mapper.column_names(schema)
            rows: List[Dict[str, Any]] = []
            truncated = False

            for row in result:
                if len(rows) >= self._config.max_rows:
                    truncated = True
                    break
                rows.append(row_mapper.to_map(schema, row))

            elapsed_ms = int((time.perf_counter() - started) * 1000)
            if truncated:
                log.warning("Result truncated at query.maxRows=%d for job %s; raise the limit to "
                            "see the rest", self._config.max_rows, job_id)
            log.info("BigQuery job %s returned %d row(s) in %d ms", job_id, len(rows), elapsed_ms)

            return QueryOutcome(columns, rows, sql, job_id, elapsed_ms, truncated)

        except gexc.GoogleAPICallError as e:
            raise DataAccessException(self._describe(e), e) from e
        except gexc.RetryError as e:
            raise DataAccessException(
                "The BigQuery query timed out before it completed. Raise query.timeoutSeconds if "
                "the table is genuinely this slow.", e) from e
        except DataAccessException:
            raise
        except Exception as e:  # noqa: BLE001 - anything else still has to reach the caller as 502
            raise DataAccessException(
                f"Unexpected failure while querying BigQuery: {e}", e) from e

    def _describe(self, e: gexc.GoogleAPICallError) -> str:
        """Turns BigQuery's error codes into something an operator can act on."""
        reason = ""
        errors = getattr(e, "errors", None) or []
        if errors and isinstance(errors[0], dict):
            reason = errors[0].get("reason", "") or ""
        message = getattr(e, "message", None) or str(e)

        if reason == "notFound":
            hint = (f" Check bigquery.projectId / dataset / table, and that bigquery.location "
                    f"('{self._config.location}') matches the dataset's region.")
        elif reason == "accessDenied":
            hint = (" The service account needs roles/bigquery.dataViewer on the dataset and "
                    "roles/bigquery.jobUser on the project.")
        elif reason == "invalidQuery":
            hint = (f" Check bigquery.banColumn ('{self._config.ban_column}') — it must exist in "
                    f"{self._config.qualified_table()}.")
        elif reason in ("rateLimitExceeded", "quotaExceeded"):
            hint = " BigQuery is rate-limiting this project; retry shortly."
        else:
            hint = ""

        suffix = f" ({reason})" if reason else ""
        return f"BigQuery rejected the query{suffix}: {message}{hint}"

    def target_table(self) -> str:
        """Exposed for the health endpoint."""
        return self._config.target_table()
