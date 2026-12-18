"""Follow-up query expansion and metadata signal extraction.

Ports of Java ``QueryExpander`` and ``QuerySignalExtractor``:
expansion adds cited endpoints / path fragments from recent turns for
retrieval only (the LLM still sees the original question); signals
(method mention, path fragment, controller names) only ever boost
during reranking — nothing is hard-filtered away.
"""

from __future__ import annotations

import re
from dataclasses import dataclass

from ..index.documents import Document

_MAX_TURNS = 6
_CITED_ENDPOINT = re.compile(
    r"\[(GET|POST|PUT|PATCH|DELETE|HEAD|OPTIONS)]\s*(/\S+)")
_PATH_FRAGMENT = re.compile(r"(/[A-Za-z0-9_\-{}]+(?:/[A-Za-z0-9_\-{}]+)*)")
_METHODS = {"GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS"}
_METHOD_WORD = re.compile(
    r"\b(get|post|put|patch|delete|head|options)\s+(endpoint|api|route|request)\b",
    re.IGNORECASE)
_CONTROLLER_SUFFIX = re.compile(r"controller$", re.IGNORECASE)


def expand_query(question: str, history: list[dict]) -> str:
    """Add endpoint/entity terms from recent turns to the query."""
    if not history:
        return question
    extra: list[str] = []
    for turn in history[-_MAX_TURNS:]:
        content = turn.get("content") if isinstance(turn, dict) else None
        if not content:
            continue
        for method, path in _CITED_ENDPOINT.findall(content):
            for value in (method, path):
                if value not in extra:
                    extra.append(value)
        for path in _PATH_FRAGMENT.findall(content):
            if len(path) > 1 and path not in extra:
                extra.append(path)
    if not extra:
        return question
    return question + " " + " ".join(extra)


@dataclass(frozen=True)
class Signals:
    method: str | None
    path_fragment: str | None
    controller_names: frozenset


def extract_signals(question: str | None,
                    documents: list[Document]) -> Signals:
    if not question:
        return Signals(None, None, frozenset())
    return Signals(_method(question), _path_fragment(question),
                   _controller_names(question, documents))


def _method(question: str) -> str | None:
    """Uppercase method token, or a method word next to endpoint/api."""
    for token in re.split(r"[^A-Za-z]+", question):
        if token in _METHODS:
            return token
    match = _METHOD_WORD.search(question)
    return match.group(1).upper() if match else None


def _path_fragment(question: str) -> str | None:
    best = None
    for fragment in _PATH_FRAGMENT.findall(question):
        if len(fragment) > 1 and (best is None
                                  or len(fragment) > len(best)):
            best = fragment
    return best


def _controller_names(question: str,
                      documents: list[Document]) -> frozenset:
    lower = question.lower()
    names = set()
    for document in documents:
        controller = document.controller
        if not controller:
            continue
        base = _CONTROLLER_SUFFIX.sub("", controller)
        if len(base) >= 3 and base.lower() in lower:
            names.add(controller)
    return frozenset(names)
