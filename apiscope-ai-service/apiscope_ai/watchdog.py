"""Parent-death watchdog for the embedded (Java-launched) mode.

When Java auto-starts this service it passes ``APISCOPE_PARENT_PID``;
if that process dies (crash, kill -9) the child must not linger as an
orphan holding the port and the vector DB. The watchdog polls the
parent PID and, once it is gone, asks the process to shut down
gracefully (SIGTERM, so lifespan shutdown flushes the index).
Disabled by default: external/Docker mode has no parent to watch.
"""

from __future__ import annotations

import asyncio
import logging
import os
import signal
from typing import Callable, Optional

log = logging.getLogger("apiscope_ai.watchdog")


def parent_alive(pid: int, kill: Callable = os.kill) -> bool:
    """True while ``pid`` exists (permission errors still mean alive)."""
    if pid <= 1 or pid == os.getpid():
        return True  # never watch init or ourselves
    try:
        kill(pid, 0)
    except ProcessLookupError:
        return False
    except PermissionError:
        return True
    except OSError:
        return True  # unknown: do not kill ourselves on a guess
    return True


async def watch_parent(pid: int, poll_seconds: float,
                       alive: Callable[[int], bool] = parent_alive,
                       on_death: Optional[Callable[[], None]] = None
                       ) -> None:
    """Poll until the parent is gone, then trigger graceful shutdown."""
    while True:
        await asyncio.sleep(max(0.05, poll_seconds))
        if not alive(pid):
            log.warning(
                "Parent process %d is gone; shutting down the AI "
                "service so it does not linger as an orphan.", pid)
            if on_death is not None:
                on_death()
            else:
                signal.raise_signal(signal.SIGTERM)
            return
