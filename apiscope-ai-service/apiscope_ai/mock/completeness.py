"""Completeness check for validated LLM mock data.

Port of Java ``MockCompleteness``: every known input must carry a
value — all path/query params and, recursively, every known body
field (nested objects complete, arrays non-empty). Anything less is
rejected as invalid rather than silently gap-filled, because there
is no fallback generator. Headers are exempt.

Decision (kept deliberately): optional query params and body
fields marked not-required must still carry values — completeness
means every known input is filled, which is what the prompt asks
the model for and what makes the generated request usable as-is.
"""

from __future__ import annotations

from typing import Any

from .endpoint import BodyField, Endpoint


def is_complete(values: dict, endpoint: Endpoint) -> bool:
    if not set(endpoint.path_params) <= set(values["pathParams"]):
        return False
    if not set(endpoint.required_query_params) <= set(values["queryParams"]):
        return False
    if not set(endpoint.optional_query_params) <= set(values["queryParams"]):
        return False
    if endpoint.request_body_type is None:
        return True
    body = values["body"]
    if not body:
        return False
    if not endpoint.request_body_fields:
        return True
    return _fields_complete(body, endpoint.request_body_fields)


def _fields_complete(obj: dict, fields: tuple[BodyField, ...]) -> bool:
    for field in fields:
        value: Any = obj.get(field.name)
        if value is None:
            return False
        if field.fields:
            if isinstance(value, list):
                if not value:
                    return False
                for item in value:
                    if not isinstance(item, dict) \
                            or not _fields_complete(item, field.fields):
                        return False
            elif isinstance(value, dict):
                if not _fields_complete(value, field.fields):
                    return False
            else:
                return False
        elif isinstance(value, list) and not value:
            return False
        elif isinstance(value, str) and not value.strip():
            return False
    return True
