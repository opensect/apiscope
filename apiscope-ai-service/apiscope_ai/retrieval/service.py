"""Hybrid retrieval: BM25 + sqlite-vec KNN cosine, RRF fused, reranked.

Port of Java ``RetrievalService``: candidates from keyword and
vector rankings are fused with reciprocal rank fusion (ranks are the
only honest common currency between BM25 scores and embedding
similarities), then a transparent rule-based rerank applies metadata
boosts (exact path fragment, method/controller match, exact
param/field name in the question, documentation completeness).
Candidates below the min-score are dropped, duplicates of the same
service+method+path collapse to one, and the best top-k become LLM
context + sources. Vector search failure degrades to keyword-only;
retrieval never throws into the chat path.
"""

from __future__ import annotations

import asyncio
import logging
import math
import re
from dataclasses import dataclass, field

from ..index.documents import Document, IndexedDocument
from ..llm.runtime_config import RuntimeLlmConfig
from ..settings import Settings
from .keyword import KeywordScorer
from .query import Signals, extract_signals

log = logging.getLogger("apiscope_ai.retrieval")

_RRF_K = 60
_MAX_BOOST = 0.50
_DOC_IDENTITY = re.compile(r"Endpoint\s*:\s*\[(\w+)]\s*(\S+)")
_PARAM_LINE = re.compile(
    r"^(?:Path Params|Required Params|Optional Params)\s*:\s*(.+)$",
    re.MULTILINE)
_BODY_FIELDS_LINE = re.compile(r"^Request Body Fields\s*:\s*(.+)$",
                               re.MULTILINE)
_BODY_LINE = re.compile(r"^Request Body\s*:\s*(.+)$", re.MULTILINE)
_FIELD_NAME = re.compile(r"([A-Za-z_][A-Za-z0-9_.]*)\s*\(")


@dataclass(frozen=True)
class RetrievedEndpoint:
    method: str | None
    path: str | None
    text: str
    score: float
    service_name: str

    def source(self) -> dict:
        return {"method": self.method, "path": self.path,
                "serviceName": self.service_name}


@dataclass
class _Candidate:
    document: Document
    keyword_relevance: float = 0.0
    vector_relevance: float = 0.0


def fuse_rankings(rankings: list[list[str]]) -> dict[str, float]:
    """RRF scores normalised so first-in-every-list scores 1.0."""
    fused: dict[str, float] = {}
    for ranking in rankings:
        for rank, key in enumerate(ranking):
            fused[key] = fused.get(key, 0.0) + 1.0 / (_RRF_K + rank + 1)
    max_possible = len(rankings) / (_RRF_K + 1)
    if max_possible > 0:
        fused = {key: score / max_possible for key, score in fused.items()}
    return fused


def _clamp(value: float) -> float:
    if not math.isfinite(value):
        return 0.0
    return max(0.0, min(1.0, value))


def _cosine(first: tuple[float, ...], second: tuple[float, ...]) -> float:
    if len(first) != len(second) or not first:
        return 0.0
    if not all(math.isfinite(v) for v in first + second):
        return 0.0
    dot = sum(a * b for a, b in zip(first, second))
    norm_first = math.sqrt(sum(a * a for a in first))
    norm_second = math.sqrt(sum(b * b for b in second))
    if norm_first == 0 or norm_second == 0:
        return 0.0
    result = dot / (norm_first * norm_second)
    return result if math.isfinite(result) else 0.0


def _cosine_rank(query_vector: tuple[float, ...],
                 indexed: list[IndexedDocument],
                 pool: int) -> list[tuple[float, IndexedDocument]]:
    return sorted(
        ((_cosine(query_vector, item.vector), item)
         for item in indexed),
        key=lambda pair: pair[0], reverse=True)[:pool]


class RetrievalService:
    def __init__(self, settings: Settings, runtime: RuntimeLlmConfig,
                 keyword_scorer: KeywordScorer | None = None,
                 vector_index=None) -> None:
        # vector_index: optional port with async query_similar(
        # vector, limit) -> [(IndexedDocument, similarity)] | None.
        # None (unit tests, KNN unavailable) falls back to in-memory
        # cosine over the indexed set — same scores, same ranking.
        self._settings = settings
        self._runtime = runtime
        self._keyword = keyword_scorer or KeywordScorer()
        self._vector_index = vector_index

    async def retrieve(self, query: str,
                       indexed: list[IndexedDocument],
                       expected_identity: str | None = None,
                       snapshot_version: int | None = None
                       ) -> list[RetrievedEndpoint]:
        """``expected_identity`` is the embedding identity that built
        ``indexed``; vector search is skipped (keyword-only) when
        the currently configured embedding identity differs, so a
        query is never embedded into the wrong vector space."""
        pool = self._settings.retrieval_candidate_pool_size
        documents = [item.document for item in indexed]
        candidates: dict[str, _Candidate] = {}

        keyword_ranking: list[str] = []
        # BM25 rebuild/score is CPU work: off the event loop. The
        # scorer's own lock makes concurrent thread use safe.
        keyword_scores = await asyncio.to_thread(
            self._keyword.score, query, list(documents),
            snapshot_version)
        for document, score in keyword_scores[:pool]:
            key = document.identity_key()
            if key not in keyword_ranking:
                keyword_ranking.append(key)
            candidate = candidates.setdefault(key, _Candidate(document))
            # Saturating normalisation: a weak absolute BM25 score stays
            # weak instead of becoming 1.0 for being the best match.
            candidate.keyword_relevance = max(
                candidate.keyword_relevance, score / (score + 3.0))

        vector_ranking = await self._vector_candidates(
            query, pool, indexed, candidates, expected_identity)

        fused = fuse_rankings([keyword_ranking, vector_ranking])
        signals = extract_signals(query, documents)
        ranked: list[RetrievedEndpoint] = []
        for key, candidate in candidates.items():
            score = self._rerank(query, candidate,
                                 fused.get(key, 0.0), signals)
            if score >= self._settings.retrieval_min_score:
                document = candidate.document
                ranked.append(RetrievedEndpoint(
                    method=document.http_method,
                    path=document.path,
                    text=document.text,
                    score=score,
                    service_name=document.service_name))
        ranked.sort(key=lambda item: item.score, reverse=True)
        result = self._dedupe(ranked)[: self._settings.top_k]
        log.debug("Retrieval: %d candidates, %d kept",
                  len(candidates), len(result))
        return result

    async def _vector_candidates(self, query: str, pool: int,
                                 indexed: list[IndexedDocument],
                                 candidates: dict[str, _Candidate],
                                 expected_identity: str | None = None
                                 ) -> list[str]:
        ranking: list[str] = []
        # Snapshot side+client atomically: the identity checked here
        # is the identity of the client that embeds the query.
        side, embedding_client = self._runtime.embedding_snapshot()
        if embedding_client is None or not indexed:
            return ranking
        if expected_identity is not None \
                and side.identity() != expected_identity:
            log.debug("Vector search skipped: embedding identity "
                      "changed since indexing")
            return ranking
        try:
            result = await embedding_client.embed(query,
                                                  record_tokens=True)
        except Exception as ex:
            log.warning("Vector search failed, keyword-only retrieval: %s",
                        type(ex).__name__)
            return ranking
        scored = None
        if self._vector_index is not None:
            knn = await self._vector_index.query_similar(
                list(result.vector), pool,
                expected_identity=expected_identity)
            if knn is not None:
                scored = [(similarity, item) for item, similarity in knn]
        if scored is None:
            # In-memory cosine fallback over a snapshot copy, off
            # the event loop (documents/vectors are immutable).
            scored = await asyncio.to_thread(
                _cosine_rank, tuple(result.vector),
                list(indexed), pool)
        for similarity, item in scored:
            document = item.document
            if document.http_method is None or document.path is None:
                identity = _DOC_IDENTITY.search(document.text)
                if identity is None:
                    continue
            key = document.identity_key()
            if key not in ranking:
                ranking.append(key)
            candidate = candidates.setdefault(key, _Candidate(document))
            # Duplicate documents keep the strongest relevance.
            candidate.vector_relevance = max(
                candidate.vector_relevance, _clamp(similarity))
        return ranking

    def _rerank(self, query: str, candidate: _Candidate,
                fused_score: float, signals: Signals) -> float:
        relevance = max(candidate.keyword_relevance,
                        candidate.vector_relevance)
        # Multiplicative: a top rank with near-zero relevance must fall
        # below min-score.
        score = fused_score * relevance
        boost = 0.0
        document = candidate.document
        if signals.path_fragment and document.path \
                and document.path.startswith(signals.path_fragment):
            boost += 0.35
        if signals.method:
            boost += 0.15 if signals.method.lower() == \
                (document.http_method or "").lower() else -0.10
        if document.controller in signals.controller_names:
            boost += 0.15
        if _exact_name_hit(query, document):
            boost += 0.20
        if _documentation_complete(document):
            boost += 0.03
        score += min(boost, _MAX_BOOST)
        if relevance <= 0.0:
            # Boosts alone must never pass min-score.
            score = min(score,
                        max(0.0, self._settings.retrieval_min_score - 0.001))
        return _clamp(score)

    @staticmethod
    def _dedupe(ranked: list[RetrievedEndpoint]) -> list[RetrievedEndpoint]:
        best: dict[str, RetrievedEndpoint] = {}
        for endpoint in ranked:
            key = (f"{endpoint.service_name.lower()}|"
                   f"{(endpoint.method or '').upper()} {endpoint.path}")
            best.setdefault(key, endpoint)
        return list(best.values())


def _exact_name_hit(query: str, document: Document) -> bool:
    """A param/field name appearing as a whole word in the question."""
    if not query:
        return False
    for name in _known_names(document):
        if len(name) < 3:
            continue
        if re.search(r"(?<![A-Za-z0-9_])" + re.escape(name)
                     + r"(?![A-Za-z0-9_])", query, re.IGNORECASE):
            return True
    return False


def _known_names(document: Document) -> list[str]:
    """Param/field names from the structured document text."""
    names: list[str] = []
    for line in _PARAM_LINE.findall(document.text):
        if line.strip().lower() == "none":
            continue
        names.extend(name.strip() for name in line.split(",")
                     if name.strip())
    fields_line = _BODY_FIELDS_LINE.search(document.text)
    if fields_line and fields_line.group(1).strip().lower() != "none":
        for dotted in _FIELD_NAME.findall(fields_line.group(1)):
            names.append(dotted.rsplit(".", 1)[-1])
    if document.path:
        names.extend(re.findall(r"\{([^}]+)}", document.path))
    return names


def _documentation_complete(document: Document) -> bool:
    fields_line = _BODY_FIELDS_LINE.search(document.text)
    if fields_line and fields_line.group(1).strip().lower() != "none":
        return True
    body_line = _BODY_LINE.search(document.text)
    return body_line is None or body_line.group(1).strip().lower() == "none"
