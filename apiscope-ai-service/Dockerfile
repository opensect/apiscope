# APIScope AI service — small Python image, non-root, loopback by
# default when published through docker-compose.yml at the repo root.
# The container binds 0.0.0.0; set APISCOPE_AI_TOKEN (same value in
# the Java app) unless the port is only published on loopback — the
# service logs a loud warning when it is not.
# Exact patch pin (not the moving 3.12-slim tag); bump deliberately.
FROM python:3.12.16-slim

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    PIP_NO_CACHE_DIR=1 \
    APISCOPE_AI_HOST=0.0.0.0 \
    APISCOPE_AI_PORT=8765 \
    APISCOPE_SQLITE_VEC_PATH=/data/apiscope-vector-store.db

WORKDIR /app
COPY pyproject.toml README.md requirements-embedded.txt ./
COPY apiscope_ai ./apiscope_ai
# Dependencies are pinned to the same exact set the embedded mode
# installs; the package itself installs without re-resolving them.
RUN pip install --no-cache-dir -r requirements-embedded.txt \
    && pip install --no-cache-dir --no-deps . \
    && useradd --create-home --uid 10001 apiscope \
    && mkdir -p /data \
    && chown -R apiscope:apiscope /app /data

USER apiscope
VOLUME ["/data"]
EXPOSE 8765

HEALTHCHECK --interval=30s --timeout=5s --start-period=10s --retries=3 \
    CMD python -c "import os, urllib.request; urllib.request.urlopen('http://127.0.0.1:' + os.environ.get('APISCOPE_AI_PORT', '8765') + '/health', timeout=4)"

CMD ["apiscope-ai-service"]
