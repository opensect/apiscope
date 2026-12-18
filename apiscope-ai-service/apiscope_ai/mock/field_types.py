"""Declared-type classification for strict mock-data validation.

Port of Java ``FieldTypes``. Validation only — never invents values.
"""

from __future__ import annotations

import re
from typing import Optional

_INTEGRAL = re.compile(r".*\b(int|integer|long|short|byte|biginteger)\b.*")
_DECIMAL = re.compile(r".*\b(double|float|bigdecimal|number)\b.*")


def is_collection(type_name: Optional[str]) -> bool:
    if not type_name:
        return False
    lowered = type_name.lower()
    return lowered.endswith("[]") or lowered.startswith(
        ("list", "set", "collection", "iterable"))


def is_integral(lower_type: str) -> bool:
    return _INTEGRAL.match(lower_type) is not None


def is_decimal(lower_type: str) -> bool:
    return _DECIMAL.match(lower_type) is not None


def element_type(type_name: Optional[str]) -> str:
    """``List<Item>`` → ``Item``; ``String[]`` → ``String``."""
    if not type_name:
        return "String"
    if type_name.endswith("[]"):
        return type_name[:-2]
    open_index = type_name.find("<")
    close_index = type_name.rfind(">")
    if open_index >= 0 and close_index > open_index:
        return type_name[open_index + 1:close_index].strip()
    return "String"
