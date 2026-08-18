"""Converts a BigQuery result row into a plain, JSON-serialisable dict.

The mapper is schema-agnostic on purpose: whatever columns the query returns become keys, in the
order BigQuery reports them, so the UI can render an unknown table without a code change.

The google-cloud-bigquery client already hands back native Python objects, so this layer only has
to make them safe to serialise, and it makes the same choices the Java backend did:

* ``NUMERIC``/``BIGNUMERIC`` become plain strings -- JavaScript numbers cannot hold their precision;
* ``BYTES`` become base64;
* ``TIMESTAMP`` becomes an ISO-8601 instant ending in ``Z``;
* ``DATE``/``DATETIME``/``TIME`` become their canonical ISO strings.
"""

from __future__ import annotations

import base64
import datetime as dt
import logging
from decimal import Decimal
from typing import Any, Dict, List, Sequence

from google.cloud.bigquery import SchemaField

log = logging.getLogger(__name__)


def column_names(schema_fields: Sequence[SchemaField]) -> List[str]:
    """Column names in schema order."""
    return [field.name for field in schema_fields]


def to_map(schema_fields: Sequence[SchemaField], row: Any) -> Dict[str, Any]:
    """Maps one result row. Keys are column names; values are str/int/float/bool/list/dict/None."""
    values = row.values() if hasattr(row, "values") else tuple(row)
    out: Dict[str, Any] = {}
    for index, field in enumerate(schema_fields):
        value = values[index] if index < len(values) else None
        out[field.name] = _convert(field, value)
    return out


def _convert(field: SchemaField, value: Any) -> Any:
    if value is None:
        return None

    # REPEATED columns arrive as a list of values, each shaped like the field's own type.
    if field.mode == "REPEATED" and isinstance(value, (list, tuple)):
        return [_convert_scalar_or_record(field, element) for element in value]

    return _convert_scalar_or_record(field, value)


def _convert_scalar_or_record(field: SchemaField, value: Any) -> Any:
    if value is None:
        return None
    if field.field_type in ("RECORD", "STRUCT"):
        sub_fields = field.fields
        if not sub_fields:
            return value
        return to_map(sub_fields, value)
    return _convert_scalar(field, value)


def _convert_scalar(field: SchemaField, value: Any) -> Any:
    try:
        if isinstance(value, bool):
            return value
        if isinstance(value, Decimal):
            # Plain (never exponent) notation, matching BigDecimal.toPlainString().
            return f"{value:f}"
        if isinstance(value, (bytes, bytearray)):
            return base64.b64encode(bytes(value)).decode("ascii")
        if isinstance(value, dt.datetime):
            if value.tzinfo is None:
                return value.isoformat()          # DATETIME: already a local, canonical string
            return value.astimezone(dt.timezone.utc).isoformat().replace("+00:00", "Z")
        if isinstance(value, (dt.date, dt.time)):
            return value.isoformat()
        if isinstance(value, (int, float, str, list, dict)):
            # int/float pass through; JSON columns arrive already parsed and stay structured.
            return value
        return str(value)
    except Exception:  # noqa: BLE001 - a display value must never fail the whole request
        log.warning("Could not convert column '%s' of type %s; returning its raw string form",
                    field.name, field.field_type, exc_info=True)
        return str(value)
