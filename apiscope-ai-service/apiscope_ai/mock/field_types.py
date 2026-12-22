"""Declared-type classification for strict mock-data validation.

Port of Java ``FieldTypes``. Validation only — never invents values.
Matching is on the simple type name with exact/generic boundaries,
so lookalike custom types (``Settings``, ``ListView``, ``Maple``)
are never misread as collections/maps.
"""

from __future__ import annotations

import re
from typing import Optional

_INTEGRAL = re.compile(r".*\b(int|integer|long|short|byte|biginteger)\b.*")
_DECIMAL = re.compile(r".*\b(double|float|bigdecimal|number)\b.*")
_COLLECTIONS = {"list", "set", "collection", "iterable"}
_MAPS = {"map", "hashmap", "treemap", "linkedhashmap"}
_BOOLEANS = {"bool", "boolean"}


def _simple_name(type_name: Optional[str]) -> str:
    """``java.util.List<Item>`` -> ``list``; ``String[]`` -> ``string``."""
    if not type_name:
        return ""
    name = type_name.strip()
    if name.endswith("[]"):
        name = name[:-2]
    generic = name.find("<")
    if generic >= 0:
        name = name[:generic]
    return name.rsplit(".", 1)[-1].strip().lower()


def is_collection(type_name: Optional[str]) -> bool:
    if not type_name:
        return False
    if type_name.strip().endswith("[]"):
        return True
    return _simple_name(type_name) in _COLLECTIONS


def is_map(type_name: Optional[str]) -> bool:
    return _simple_name(type_name) in _MAPS


def is_object(type_name: Optional[str]) -> bool:
    return _simple_name(type_name) == "object"


def is_boolean(type_name: Optional[str]) -> bool:
    return _simple_name(type_name) in _BOOLEANS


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
