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
_MAX_DEPTH = 6  # aligned with endpoint MAX_FIELD_DEPTH


def cap(text: Any) -> str:
    if text is None:
        return ""
    trimmed = str(text).strip()
    return trimmed[:MAX_TEXT_LENGTH]


def sanitize(node: Any, depth: int,
             secret_context: bool = False) -> Any:
    """Capped free-form value; inside a secret-named object every
    string leaf is placeholdered, however innocuous its own key."""
    if isinstance(node, dict):
        if depth > _MAX_DEPTH:
            return {}
        result: dict[str, Any] = {}
        for key, value in node.items():
            if len(result) >= _MAX_KEYS:
                break
            # Only string values are replaced at the top level:
            # tokenCount: 5 is a number about a token, not a
            # credential. A secret-named object propagates the
            # context to all of its nested string leaves.
            secret = secret_context or secrets.is_secret(key)
            if secret and isinstance(value, str):
                result[key] = secrets.placeholder(key)
            else:
                result[key] = sanitize(value, depth + 1, secret)
        return result
    if isinstance(node, list):
        if depth > _MAX_DEPTH:
            return []
        return [sanitize(item, depth + 1, secret_context)
                for item in node[:_MAX_ITEMS]]
    if isinstance(node, bool) or node is None:
        return node
    if isinstance(node, (int, float)):
        if isinstance(node, float) and not math.isfinite(node):
            return None
        if isinstance(node, int) and abs(node) > 2 ** 63 - 1:
            return None
        return node
    return cap(node)
