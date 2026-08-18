"""Request-body parsing, kept separate so a malformed body produces a 400 rather than a 500.

FastAPI would normally bind and validate the body itself, but its automatic 422 does not carry the
``error``/``code`` shape the frontend reads. Parsing the raw bytes here preserves the exact
messages and status codes the Spring Boot backend returned.
"""

from __future__ import annotations

import json
from typing import Optional, Type, TypeVar

from pydantic import BaseModel, ValidationError

from app.exception.errors import ValidationException

T = TypeVar("T", bound=BaseModel)


def parse(body: Optional[bytes], model: Type[T]) -> T:
    """Parses a request body into ``model``, turning malformed JSON into a 400."""
    if not body:
        raise ValidationException(
            'Request body is empty. Expected JSON such as {"bans":["BAN001"]}.')
    try:
        payload = json.loads(body)
    except (json.JSONDecodeError, UnicodeDecodeError) as e:
        raise ValidationException(f"Request body is not valid JSON: {e}") from None

    if payload is None:
        raise ValidationException("Request body parsed to null. Expected a JSON object.")
    if not isinstance(payload, dict):
        raise ValidationException(
            f"Request body must be a JSON object, but was {type(payload).__name__}.")

    try:
        return model.model_validate(payload)
    except ValidationError as e:
        first = e.errors()[0]
        location = ".".join(str(part) for part in first["loc"]) or "body"
        raise ValidationException(f"Request body is not valid: {location}: {first['msg']}") from None
