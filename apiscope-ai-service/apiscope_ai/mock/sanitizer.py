"""Sanitizes free-form LLM JSON (unknown body structure, e.g. Map).

Port of Java ``MockValueSanitizer``: capped keys, depth, list size
and string length, with secret-looking string values replaced by
placeholders.
"""

from __future__ import annotations

import math
from typing import Any

from . import secrets

MAX_TEXT_LENGTH = 500
_MAX_KEYS = 50
_MAX_ITEMS = 10
_MAX_DEPTH = 4


def cap(text: Any) -> str:
    if text is None:
        return ""
    trimmed = str(text).strip()
    return trimmed[:MAX_TEXT_LENGTH]


def sanitize(node: Any, depth: int) -> Any:
    if isinstance(node, dict):
        if depth > _MAX_DEPTH:
            return {}
        result: dict[str, Any] = {}
        for key, value in node.items():
            if len(result) >= _MAX_KEYS:
                break
            # Only string values are replaced: tokenCount: 5 is a
            # number about a token, not a credential.
            if secrets.is_secret(key) and isinstance(value, str):
                result[key] = secrets.placeholder(key)
            else:
                result[key] = sanitize(value, depth + 1)
        return result
    if isinstance(node, list):
        return [sanitize(item, depth + 1) for item in node[:_MAX_ITEMS]]
    if isinstance(node, bool) or node is None:
        return node
    if isinstance(node, (int, float)):
        if isinstance(node, float) and not math.isfinite(node):
            return None
        return node
    return cap(node)
