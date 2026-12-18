# APIScope AI service — small Python image, non-root, loopback by
# default when published through docker-compose.yml at the repo root.
FROM python:3.12-slim

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    PIP_NO_CACHE_DIR=1 \
    APISCOPE_AI_HOST=0.0.0.0 \
    APISCOPE_AI_PORT=8765 \
    APISCOPE_VECTOR_STORE_PATH=/data/apiscope-vector-store.json

WORKDIR /app
COPY pyproject.toml README.md ./
COPY apiscope_ai ./apiscope_ai
RUN pip install --no-cache-dir . \
    && useradd --create-home --uid 10001 apiscope \
    && mkdir -p /data \
    && chown -R apiscope:apiscope /app /data

USER apiscope
VOLUME ["/data"]
EXPOSE 8765

HEALTHCHECK --interval=30s --timeout=5s --start-period=10s --retries=3 \
    CMD python -c "import urllib.request; urllib.request.urlopen('http://127.0.0.1:8765/health', timeout=4)"

CMD ["apiscope-ai-service"]
