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


def _text(value: Any) -> Optional[str]:
    return value if isinstance(value, str) else None


def _names(value: Any) -> tuple[str, ...]:
    if not isinstance(value, list):
        return ()
    return tuple(item for item in value if isinstance(item, str))


def _params(value: Any) -> tuple[ParamInfo, ...]:
    if not isinstance(value, list):
        return ()
    params = []
    for item in value:
        if isinstance(item, dict) and isinstance(item.get("name"), str):
            params.append(ParamInfo(name=item["name"],
                                    required=item.get("required") is True))
    return tuple(params)


def _fields(value: Any, depth: int = 1) -> tuple[BodyField, ...]:
    if not isinstance(value, list) or depth > MAX_FIELD_DEPTH:
        return ()
    fields = []
    for item in value:
        if not isinstance(item, dict) \
                or not isinstance(item.get("name"), str):
            continue
        fields.append(BodyField(
            name=item["name"],
            type=_text(item.get("type")),
            fields=_fields(item.get("fields"), depth + 1),
            required=item.get("required") is True,
            constraints=_names(item.get("constraints")),
        ))
    return tuple(fields)


def parse_endpoint(raw: Any) -> Endpoint:
    data = raw if isinstance(raw, dict) else {}
    return Endpoint(
        path=_text(data.get("path")),
        http_method=_text(data.get("httpMethod")),
        controller_name=_text(data.get("controllerName")),
        controller_package=_text(data.get("controllerPackage")),
        method_name=_text(data.get("methodName")),
        description=_text(data.get("description")),
        path_params=_names(data.get("pathParams")),
        required_query_params=_names(data.get("requiredQueryParams")),
        optional_query_params=_names(data.get("optionalQueryParams")),
        request_body_type=_text(data.get("requestBodyType")),
        request_body_fields=_fields(data.get("requestBodyFields")),
        response_type=_text(data.get("responseType")),
        deprecated=data.get("deprecated") is True,
        auth_required=data.get("authRequired") is True,
        service_name=_text(data.get("serviceName")),
        consumes=_names(data.get("consumes")),
        produces=_names(data.get("produces")),
        header_params=_params(data.get("headerParams")),
        cookie_params=_params(data.get("cookieParams")),
        response_fields=_fields(data.get("responseFields")),
    )
