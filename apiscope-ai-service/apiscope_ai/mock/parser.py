"""Strict validation of LLM mock-data output.

Port of Java ``MockResponseParser``: the model is untrusted input —
only known param/field names survive, values are type-checked or
coerced against the scanned metadata, extras are dropped, sizes are
capped, and secret-looking fields are replaced with placeholders
regardless of what the model returned. Anything unparseable yields
``None`` so the caller reports invalid mock data (no fallback).
"""

from __future__ import annotations

import json
import math
import re
from typing import Any, Optional

from . import field_types, sanitizer, secrets
from .endpoint import MAX_FIELD_DEPTH, BodyField, Endpoint

MAX_HEADERS = 10
_MAX_DEPTH = MAX_FIELD_DEPTH  # aligned with endpoint parsing
_BLOCKED_HEADERS = {
    "host", "content-length", "connection", "cookie", "set-cookie",
    "transfer-encoding", "x-forwarded-for", "x-forwarded-host",
    "x-forwarded-proto", "x-apiscope-admin-token",
    "x-apiscope-peer-token", "x-apiscope-ai-token", "x-flow-trace-id",
    "forwarded", "x-real-ip", "x-original-url", "x-rewrite-url",
    "x-host", "x-forwarded-server", "x-forwarded-port",
}
_ALWAYS_ALLOWED_HEADERS = {"content-type": "Content-Type",
                           "authorization": "Authorization"}
_HEADER_NAME = re.compile(r"[A-Za-z0-9-]+\Z")


def parse(llm_output: Optional[str],
          endpoint: Endpoint) -> Optional[dict]:
    """Validated ``{pathParams, queryParams, headers, body}`` or None."""
    root = _read_json_object(llm_output)
    if root is None:
        return None
    values = root["values"] if isinstance(root.get("values"), dict) else root
    query_names = list(endpoint.required_query_params) \
        + list(endpoint.optional_query_params)
    return {
        "pathParams": _known_params(values.get("pathParams"),
                                    list(endpoint.path_params)),
        "queryParams": _known_params(values.get("queryParams"), query_names),
        "headers": _safe_headers(values.get("headers"), endpoint),
        "body": _body(values.get("body"), endpoint),
    }


def _read_json_object(output: Optional[str]) -> Optional[dict]:
    """Extract the JSON object, tolerating code fences/prose around it."""
    if not output or not output.strip():
        return None
    start = output.find("{")
    end = output.rfind("}")
    if start < 0 or end <= start:
        return None
    try:
        node = json.loads(output[start:end + 1])
    except (ValueError, RecursionError):
        return None
    return node if isinstance(node, dict) else None


def _is_scalar(value: Any) -> bool:
    return value is None or isinstance(value, (str, int, float, bool))


def _clean_inline(value: Any) -> str:
    """Scalar text with CR/LF/control characters stripped, for
    values later placed in headers or request params."""
    text = _scalar_text(value)
    return "".join(ch if ord(ch) >= 0x20 and ord(ch) != 0x7F else " "
                   for ch in text).strip()


def _scalar_text(value: Any) -> str:
    if isinstance(value, bool):
        return "true" if value else "false"
    return str(value)


def _known_params(node: Any, known_names: list[str]) -> dict:
    """Only known names, scalar values coerced to capped strings."""
    result: dict[str, Any] = {}
    if not isinstance(node, dict):
        return result
    for name in known_names:
        if secrets.is_secret(name):
            result[name] = secrets.placeholder(name)
            continue
        value = node.get(name)
        if value is not None and _is_scalar(value):
            text = sanitizer.cap(_clean_inline(value))
            if text:
                result[name] = text
    return result


def _safe_headers(node: Any, endpoint: Endpoint) -> dict:
    """Allowlisted headers only: declared params + Content-Type/Auth.

    Anything else the model invents — forwarding/proxy headers,
    APIScope's own token headers, arbitrary extras — is dropped,
    because generated headers are later sent with a real request.
    Blocked names stay blocked even if declared.
    """
    result: dict[str, Any] = {}
    if not isinstance(node, dict):
        return result
    allowed: dict[str, str] = {}
    for param in endpoint.header_params:
        # Declared names are validated too: a malformed declared
        # name must never become a sent header name.
        if _HEADER_NAME.match(param.name):
            allowed[param.name.lower()] = param.name
    for lower, canonical in _ALWAYS_ALLOWED_HEADERS.items():
        allowed.setdefault(lower, canonical)
    for name, value in node.items():
        if len(result) >= MAX_HEADERS:
            break
        lower = name.lower()
        canonical = allowed.get(lower)
        if canonical is None or not _HEADER_NAME.match(name) \
                or lower in _BLOCKED_HEADERS \
                or value is None or not _is_scalar(value):
            continue
        cleaned = (secrets.placeholder(canonical)
                   if secrets.is_secret(canonical)
                   else sanitizer.cap(_clean_inline(value)))
        if cleaned:
            result[canonical] = cleaned
    return result


def _body(node: Any, endpoint: Endpoint) -> Optional[dict]:
    if endpoint.request_body_type is None:
        return None
    if not isinstance(node, dict):
        return {}
    if not endpoint.request_body_fields:
        sanitized = sanitizer.sanitize(node, 1)
        return sanitized if isinstance(sanitized, dict) else {}
    return _known_fields(node, endpoint.request_body_fields, 1)


def _known_fields(node: dict, fields: tuple[BodyField, ...],
                  depth: int, secret_context: bool = False) -> dict:
    result: dict[str, Any] = {}
    for field in fields:
        value = node.get(field.name)
        if secret_context or secrets.is_secret(field.name, field.type):
            # A secret-named object keeps its shape with every leaf
            # placeholdered; a secret scalar is placeholdered whole.
            if field.fields and isinstance(value, dict) \
                    and depth < _MAX_DEPTH:
                result[field.name] = _known_fields(
                    value, field.fields, depth + 1, secret_context=True)
            elif field.fields and isinstance(value, list) \
                    and depth < _MAX_DEPTH:
                result[field.name] = [
                    _known_fields(item, field.fields, depth + 1,
                                  secret_context=True)
                    for item in value[:10] if isinstance(item, dict)
                ] or [secrets.placeholder(field.name)]
            elif isinstance(value, (dict, list)):
                result[field.name] = sanitizer.sanitize(
                    value, depth, secret_context=True)
            else:
                result[field.name] = secrets.placeholder(field.name)
            continue
        if value is None:
            continue
        coerced = _coerce(value, field, depth)
        if coerced is not None and _satisfies_constraints(coerced, field):
            result[field.name] = coerced
    return result


def _coerce(value: Any, field: BodyField, depth: int) -> Any:
    type_name = field.type or ""
    lower = type_name.lower()
    if field.fields and depth < _MAX_DEPTH:
        if field_types.is_collection(type_name):
            if not isinstance(value, list):
                return None
            items = [_known_fields(item, field.fields, depth + 1)
                     for item in value[:10] if isinstance(item, dict)]
            return items or None
        return _known_fields(value, field.fields, depth + 1) \
            if isinstance(value, dict) else None
    if field_types.is_collection(type_name):
        if not isinstance(value, list):
            return None
        element = field_types.element_type(type_name)
        items = []
        for item in value:
            coerced = _coerce_scalar(item, element)
            if coerced is not None and len(items) < 10:
                items.append(coerced)
        return items or None
    if field_types.is_map(type_name) or field_types.is_object(type_name):
        return sanitizer.sanitize(value, depth) \
            if isinstance(value, dict) else None
    return _coerce_scalar(value, type_name)


def _satisfies_constraints(value: Any, field: BodyField) -> bool:
    """Cheap Min/Max/Size/Length validation; Pattern is not evaluated."""
    for constraint in field.constraints:
        try:
            if isinstance(value, (int, float)) \
                    and not isinstance(value, bool):
                numeric = float(value)
                for prefix in ("Min(", "DecimalMin("):
                    if constraint.startswith(prefix) \
                            and numeric < _constraint_value(constraint):
                        return False
                for prefix in ("Max(", "DecimalMax("):
                    if constraint.startswith(prefix) \
                            and numeric > _constraint_value(constraint):
                        return False
            size = len(value) if isinstance(value, (str, list)) else -1
            if size >= 0 and constraint.startswith(("Size(", "Length(")):
                if size < _constraint_bound(constraint, "min="):
                    return False
                if size > _constraint_bound(constraint, "max="):
                    return False
        except (ValueError, IndexError, OverflowError):
            continue  # unparseable constraint text: ignore it
    return True


def _constraint_value(constraint: str) -> float:
    start = constraint.index("value=")
    end = constraint.index(")", start)
    return float(constraint[start + 6:end].strip())


def _constraint_bound(constraint: str, key: str) -> int:
    start = constraint.find(key)
    if start < 0:
        return 0 if key == "min=" else 2**31 - 1
    end = start + len(key)
    while end < len(constraint) \
            and (constraint[end].isdigit() or constraint[end] == "-"):
        end += 1
    return int(constraint[start + len(key):end])


def _coerce_scalar(value: Any, type_name: Optional[str]) -> Any:
    if value is None or not _is_scalar(value):
        return None
    lower = (type_name or "").lower()
    try:
        if field_types.is_boolean(type_name):
            if isinstance(value, bool):
                return value
            text = _scalar_text(value).strip().lower()
            return {"true": True, "false": False}.get(text)
        if field_types.is_integral(lower):
            if isinstance(value, bool):
                return None
            if isinstance(value, (int, float)):
                # Strict: 1.9 must not silently truncate to 1, and
                # absurd magnitudes are rejected, not echoed huge.
                if isinstance(value, float) \
                        and not math.isfinite(value):
                    return None
                number = int(value) if float(value).is_integer() \
                    else None
                return number if number is not None \
                    and abs(number) <= 2 ** 63 - 1 else None
            number = int(str(value).strip())
            return number if abs(number) <= 2 ** 63 - 1 else None
        if field_types.is_decimal(lower):
            if isinstance(value, bool):
                return None
            parsed = float(value) if isinstance(value, (int, float)) \
                else float(str(value).strip())
            return parsed if math.isfinite(parsed) else None
    except (ValueError, OverflowError):
        return None
    text = sanitizer.cap(_scalar_text(value))
    return text or None
