"""``python -m apiscope_ai`` — serve on APISCOPE_AI_HOST:PORT."""

from __future__ import annotations

import logging

import uvicorn

from .main import create_app
from .observability import CorrelationLogFilter
from .settings import Settings, non_loopback_warning


def main() -> None:
    handler = logging.StreamHandler()
    handler.addFilter(CorrelationLogFilter())
    logging.basicConfig(
        level=logging.INFO,
        format="%(asctime)s %(levelname)s %(name)s "
               "[%(correlation_id)s] %(message)s",
        handlers=[handler])
    settings = Settings.from_env()
    warning = non_loopback_warning(settings)
    if warning:
        logging.getLogger("apiscope_ai").warning("%s", warning)
    # Access logs stay off: our structured request line carries
    # method/path/status/duration/correlation only — never headers,
    # query or bodies (API keys ride in some bodies).
    uvicorn.run(create_app(settings), host=settings.host,
                port=settings.port, access_log=False, workers=1,
                server_header=False, date_header=False,
                timeout_graceful_shutdown=10, ws="none")


if __name__ == "__main__":
    main()
