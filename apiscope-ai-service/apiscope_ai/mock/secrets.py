"""Secret-looking field names always get an obvious placeholder.

Port of Java ``SecretFieldPolicy``: matching is by name tokens
(camelCase / snake_case split), not substrings, and a measure suffix
makes a name non-secret — ``tokenCount``, ``passwordLength`` and
``tokenExpiry`` are numbers about a secret, not the secret itself. A
declared non-string type is likewise never replaced.
"""

from __future__ import annotations

import re
from typing import Optional

from .field_types import is_boolean, is_decimal, is_integral

_SECRET_TOKENS = {"password", "passwd", "pwd", "token", "secret",
                  "authorization", "credential", "credentials",
                  "apikey", "session", "jwt", "otp", "cookie",
                  "cookies", "csrf", "xsrf", "bearer"}
_KEY_PREFIXES = {"api", "access", "private", "auth", "secret"}
_MEASURE_TOKENS = {"count", "length", "size", "total", "number",
                   "amount", "type", "kind", "format", "expiry",
                   "expires", "ttl", "age", "required", "enabled",
                   "present", "exists"}

_CAMEL_LOWER = re.compile(r"([a-z0-9])([A-Z])")
_CAMEL_UPPER = re.compile(r"([A-Z]+)([A-Z][a-z])")
_NON_TOKEN = re.compile(r"[^a-z0-9]+")


def tokens(name: Optional[str]) -> list[str]:
    if not name or not name.strip():
        return []
    spaced = _CAMEL_UPPER.sub(r"\1 \2", _CAMEL_LOWER.sub(r"\1 \2", name))
    return [raw for raw in _NON_TOKEN.split(spaced.lower()) if raw]


def is_secret(name: Optional[str],
              declared_type: Optional[str] = None) -> bool:
    if declared_type:
        lower = declared_type.lower()
        if is_integral(lower) or is_decimal(lower) \
                or is_boolean(declared_type):
            return False
    name_tokens = tokens(name)
    for index, token in enumerate(name_tokens):
        secret_token = token in _SECRET_TOKENS or (
            token == "key" and index > 0
            and name_tokens[index - 1] in _KEY_PREFIXES)
        if not secret_token:
            continue
        if any(later in _MEASURE_TOKENS
               for later in name_tokens[index + 1:]):
            return False
        return True
    return False


def placeholder(name: Optional[str]) -> str:
    lower = (name or "").lower()
    if "authorization" in lower:
        return "Bearer test-token-123"
    if "password" in lower or "passwd" in lower or "pwd" in lower:
        return "test-password-123"
    if "token" in lower or "jwt" in lower or "bearer" in lower:
        return "test-token-123"
    if "session" in lower:
        return "test-session-123"
    if "cookie" in lower:
        return "test-cookie-123"
    if "otp" in lower:
        return "123456"
    if "key" in lower:
        return "test-api-key-123"
    return "test-secret-123"
