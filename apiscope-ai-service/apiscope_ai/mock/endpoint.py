"""Endpoint metadata as Java serializes ``ApiEndpointMetadata``.

The Java app resolves authoritative metadata from its scanner and
sends the full object; this module parses it defensively (unknown
fields ignored, missing lists empty) into the shape mock-data
generation needs.
"""

from __future__ import annotations

from dataclasses import dataclass, field
from typing import Any, Optional

MAX_FIELD_DEPTH = 6
# Parse-time caps (mirroring the prompt caps in prompt.py): counts
# and string lengths are bounded here so completeness/parser walks
# over a hostile endpoint object stay bounded too.
MAX_PARAMS_PER_LIST = 100
MAX_FIELDS_TOTAL = 200
MAX_CONSTRAINTS_PER_FIELD = 5
MAX_NAME_LENGTH = 200
MAX_TYPE_LENGTH = 200
MAX_CONSTRAINT_LENGTH = 200
MAX_MEDIA_TYPES = 20
MAX_DESCRIPTION_LENGTH = 1000
MAX_PATH_LENGTH = 1000


@dataclass(frozen=True)
class ParamInfo:
    name: str
    required: bool = False


@dataclass(frozen=True)
class BodyField:
    name: str
    type: Optional[str] = None
    fields: tuple["BodyField", ...] = ()
    required: bool = False
    constraints: tuple[str, ...] = ()


@dataclass(frozen=True)
class Endpoint:
    path: Optional[str] = None
    http_method: Optional[str] = None
    controller_name: Optional[str] = None
    controller_package: Optional[str] = None
    method_name: Optional[str] = None
    description: Optional[str] = None
    path_params: tuple[str, ...] = ()
    required_query_params: tuple[str, ...] = ()
    optional_query_params: tuple[str, ...] = ()
    request_body_type: Optional[str] = None
    request_body_fields: tuple[BodyField, ...] = ()
    response_type: Optional[str] = None
    deprecated: bool = False
    auth_required: bool = False
    service_name: Optional[str] = None
    consumes: tuple[str, ...] = ()
    produces: tuple[str, ...] = ()
    header_params: tuple[ParamInfo, ...] = ()
    cookie_params: tuple[ParamInfo, ...] = ()
    response_fields: tuple[BodyField, ...] = field(default=())


def _text(value: Any,
          limit: int = MAX_NAME_LENGTH) -> Optional[str]:
    return value[:limit] if isinstance(value, str) else None


def _names(value: Any,
           limit: int = MAX_PARAMS_PER_LIST) -> tuple[str, ...]:
    if not isinstance(value, list):
        return ()
    return tuple(item[:MAX_NAME_LENGTH] for item in value[:limit]
                 if isinstance(item, str))


def _params(value: Any) -> tuple[ParamInfo, ...]:
    if not isinstance(value, list):
        return ()
    params = []
    for item in value[:MAX_PARAMS_PER_LIST]:
        if isinstance(item, dict) and isinstance(item.get("name"), str):
            params.append(ParamInfo(
                name=item["name"][:MAX_NAME_LENGTH],
                required=item.get("required") is True))
    return tuple(params)


def _fields(value: Any, depth: int = 1,
            budget: list[int] | None = None) -> tuple[BodyField, ...]:
    if not isinstance(value, list) or depth > MAX_FIELD_DEPTH:
        return ()
    if budget is None:
        budget = [0]
    fields = []
    for item in value:
        if budget[0] >= MAX_FIELDS_TOTAL:
            break
        if not isinstance(item, dict) \
                or not isinstance(item.get("name"), str):
            continue
        budget[0] += 1
        fields.append(BodyField(
            name=item["name"][:MAX_NAME_LENGTH],
            type=_text(item.get("type"), MAX_TYPE_LENGTH),
            fields=_fields(item.get("fields"), depth + 1, budget),
            required=item.get("required") is True,
            constraints=tuple(
                constraint[:MAX_CONSTRAINT_LENGTH]
                for constraint in _names(
                    item.get("constraints"),
                    MAX_CONSTRAINTS_PER_FIELD)),
        ))
    return tuple(fields)


def parse_endpoint(raw: Any) -> Endpoint:
    data = raw if isinstance(raw, dict) else {}
    return Endpoint(
        path=_text(data.get("path"), MAX_PATH_LENGTH),
        http_method=_text(data.get("httpMethod"), 20),
        controller_name=_text(data.get("controllerName")),
        controller_package=_text(data.get("controllerPackage"), 500),
        method_name=_text(data.get("methodName")),
        description=_text(data.get("description"),
                          MAX_DESCRIPTION_LENGTH),
        path_params=_names(data.get("pathParams")),
        required_query_params=_names(data.get("requiredQueryParams")),
        optional_query_params=_names(data.get("optionalQueryParams")),
        request_body_type=_text(data.get("requestBodyType"),
                                MAX_TYPE_LENGTH),
        request_body_fields=_fields(data.get("requestBodyFields")),
        response_type=_text(data.get("responseType"), MAX_TYPE_LENGTH),
        deprecated=data.get("deprecated") is True,
        auth_required=data.get("authRequired") is True,
        service_name=_text(data.get("serviceName")),
        consumes=_names(data.get("consumes"), MAX_MEDIA_TYPES),
        produces=_names(data.get("produces"), MAX_MEDIA_TYPES),
        header_params=_params(data.get("headerParams")),
        cookie_params=_params(data.get("cookieParams")),
        response_fields=_fields(data.get("responseFields")),
    )
