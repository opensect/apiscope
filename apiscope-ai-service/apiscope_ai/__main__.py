"""``python -m apiscope_ai`` — serve on APISCOPE_AI_HOST:PORT."""

from __future__ import annotations

import logging

import uvicorn

from .main import create_app
from .settings import Settings


def main() -> None:
    logging.basicConfig(
        level=logging.INFO,
        format="%(asctime)s %(levelname)s %(name)s %(message)s")
    settings = Settings.from_env()
    # Access logs stay off: request lines add nothing here and the
    # service handles API keys in bodies (never logged either way).
    uvicorn.run(create_app(settings), host=settings.host,
                port=settings.port, access_log=False)


if __name__ == "__main__":
    main()
