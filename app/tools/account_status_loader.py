"""One-off operational tool: uploads a local CSV into a BigQuery table in the configured dataset.

Not part of the served application -- run it directly when a table needs (re)loading::

    python -m app.tools.account_status_loader [tableName] [csvFile]

The schema is declared explicitly (all STRING, underscore names) rather than autodetected:
autodetect keeps the CSV's spaced header names and turns id columns into INTEGER, which strips
their leading zeros. The table is replaced wholesale (WRITE_TRUNCATE), so re-running is safe.
"""

from __future__ import annotations

import sys
from pathlib import Path
from typing import Sequence

from google.cloud import bigquery

from app.config.app_config import AppConfig
from app.config.bigquery_client import create_client
from app.logging_config import configure

SCHEMA = [
    bigquery.SchemaField("Billing_Account_Number", "STRING"),
    bigquery.SchemaField("Account_Type", "STRING"),
    bigquery.SchemaField("OM_AMS_ID", "STRING"),
    bigquery.SchemaField("C360_Address_ID", "STRING"),
    bigquery.SchemaField("OM_Account_Status", "STRING"),
    bigquery.SchemaField("C360_Account_Status", "STRING"),
    bigquery.SchemaField("BRIM_Account_Status", "STRING"),
]

DEFAULT_TABLE = "account_status"
DEFAULT_CSV = "bquxjob_680ea106_19fecb0b10c.csv"


def main(argv: Sequence[str] | None = None) -> int:
    args = list(argv if argv is not None else sys.argv[1:])
    positional = [a for a in args if not a.startswith("-")]

    table_name = positional[0] if positional else DEFAULT_TABLE
    csv = Path(positional[1] if len(positional) > 1 else DEFAULT_CSV)
    if not csv.is_file():
        print(f"CSV file not found: {csv.resolve()}", file=sys.stderr)
        return 1

    configure()
    config = AppConfig.load(AppConfig.parse_cli_overrides(args))
    client = create_client(config)
    table_id = f"{config.project_id}.{config.dataset}.{table_name}"

    job_config = bigquery.LoadJobConfig(
        source_format=bigquery.SourceFormat.CSV,
        skip_leading_rows=1,
        schema=SCHEMA,
        write_disposition=bigquery.WriteDisposition.WRITE_TRUNCATE,
    )

    print(f"Loading {csv.resolve()} into {table_id} ...")
    with csv.open("rb") as source:
        job = client.load_table_from_file(
            source, table_id, job_config=job_config, location=config.location)
    job.result()   # blocks until the load finishes

    if job.errors:
        print(f"Load FAILED: {job.errors}", file=sys.stderr)
        return 1

    table = client.get_table(table_id)
    print(f"Load OK. Rows: {table.num_rows}")
    print("Schema:")
    for field in table.schema:
        print(f"  {field.name:<30} {field.field_type}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
