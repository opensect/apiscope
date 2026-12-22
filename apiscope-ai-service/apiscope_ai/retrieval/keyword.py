"""In-memory BM25 keyword scorer over endpoint documents.

Port of Java ``KeywordScorer``: field-weighted terms (path and
parameter/field names count most), camelCase splitting and light
stemming. The Java scorer read scanned metadata directly; here the
same fields arrive as document metadata plus the structured document
text, so terms come from metadata (weighted as in Java) and from the
text at weight 1 — the text carries parameter names, body fields,
description and types exactly as scanned.
"""

from __future__ import annotations

import math
import re
import threading
from collections import Counter

from ..index.documents import Document

_K1 = 1.2
_B = 0.75
_STOPWORDS = {
    "the", "a", "an", "how", "do", "does", "i", "to", "of", "for",
    "in", "on", "is", "are", "what", "which", "show", "me", "give",
    "get", "list", "all", "with", "and", "or", "this", "that", "api",
}
_CAMEL = re.compile(r"([a-z0-9])([A-Z])")
_NON_TOKEN = re.compile(r"[^a-z0-9]+")


def _stem(token: str) -> str:
    if token.endswith("ies") and len(token) > 4:
        return token[:-3] + "y"
    if token.endswith("s") and len(token) > 3 \
            and not token.endswith("ss") and not token.endswith("us"):
        return token[:-1]
    return token


def tokenize(text: str | None) -> list[str]:
    """Lowercase tokens with camelCase splitting and light stemming."""
    if not text or not text.strip():
        return []
    spaced = _CAMEL.sub(r"\1 \2", text)
    tokens = []
    for raw in _NON_TOKEN.split(spaced.lower()):
        stemmed = _stem(raw)
        # Stopwords checked before and after stemming ("APIs" → "api").
        if len(raw) < 2 or raw in _STOPWORDS or stemmed in _STOPWORDS:
            continue
        tokens.append(stemmed)
    return tokens


def _document_terms(document: Document) -> Counter:
    terms: Counter = Counter()

    def add(text: str | None, weight: float) -> None:
        for term in tokenize(text):
            terms[term] += weight

    metadata = document.metadata
    add(document.path, 3.0)
    add(document.http_method, 2.0)
    add(document.controller, 2.0)
    package = metadata.get("package")
    add(package if isinstance(package, str) else None, 1.0)
    method = metadata.get("method")
    add(method if isinstance(method, str) else None, 2.0)
    # Structured text: params, body fields, description, types.
    add(document.text, 1.0)
    return terms


class KeywordScorer:
    """BM25 over a document snapshot; rebuilt only when the set changes."""

    def __init__(self) -> None:
        # Scoring/rebuild run in worker threads (asyncio.to_thread);
        # one lock keeps a rebuild from racing a concurrent score.
        self._lock = threading.Lock()
        self._snapshot_key: tuple | None = None
        self._snapshot_version: int | None = None
        self._snapshot_documents: list[Document] = []
        self._frequencies: list[Counter] = []
        self._doc_lengths: list[float] = []
        self._idf: dict[str, float] = {}
        self._average_length = 0.0

    def score(self, query: str,
              documents: list[Document],
              snapshot_version: int | None = None
              ) -> list[tuple[Document, float]]:
        """Positive BM25 scores per document, best first.

        ``snapshot_version`` (the index version) lets repeat queries
        skip even building the snapshot key; without it the key is
        (id, cached text hash, canonical metadata) per document —
        metadata changes rebuild, and no corpus text is rehashed.
        """
        with self._lock:
            self._ensure_index(documents, snapshot_version)
            terms = tokenize(query)
            if not terms or not documents:
                return []
            ranked = []
            for index, document in enumerate(documents):
                value = self._bm25(terms, index)
                if value > 0:
                    ranked.append((document, value))
            ranked.sort(key=lambda item: item[1], reverse=True)
            return ranked

    def _bm25(self, terms: list[str], doc_index: int) -> float:
        frequencies = self._frequencies[doc_index]
        doc_length = self._doc_lengths[doc_index]
        score = 0.0
        for term in terms:
            tf = frequencies.get(term, 0.0)
            if tf == 0:
                continue
            idf = self._idf.get(term, 0.0)
            denominator = tf + _K1 * (
                1 - _B + _B * doc_length / max(self._average_length, 1.0))
            score += idf * tf * (_K1 + 1) / denominator
        return score

    def _ensure_index(self, documents: list[Document],
                      snapshot_version: int | None = None) -> None:
        if snapshot_version is not None \
                and snapshot_version == self._snapshot_version \
                and len(documents) == len(self._snapshot_documents):
            return
        key = tuple((doc.id, doc.hash, doc.metadata_key())
                    for doc in documents)
        if key == self._snapshot_key:
            self._snapshot_version = snapshot_version
            self._snapshot_documents = list(documents)
            return
        frequencies: list[Counter] = []
        doc_lengths: list[float] = []
        document_frequency: Counter = Counter()
        total_length = 0.0
        for document in documents:
            terms = _document_terms(document)
            length = sum(terms.values())
            frequencies.append(terms)
            doc_lengths.append(length)
            total_length += length
            for term in terms:
                document_frequency[term] += 1
        count = len(documents)
        self._idf = {
            term: math.log(1 + (count - df + 0.5) / (df + 0.5))
            for term, df in document_frequency.items()
        }
        self._frequencies = frequencies
        self._doc_lengths = doc_lengths
        self._average_length = total_length / count if count else 0.0
        self._snapshot_key = key
        self._snapshot_version = snapshot_version
        self._snapshot_documents = list(documents)
