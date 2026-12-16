"""Append human-readable Spectra traces outside the web server's static root."""

import logging
from datetime import UTC, datetime
from pathlib import Path

from .constants import LOG_DIR

logger = logging.getLogger(__name__)


def write(path, message):
    """Append one UTC entry without interrupting a turn if logging fails."""
    if not path:
        return
    try:
        path = Path(path)
        path.parent.mkdir(parents=True, exist_ok=True)
        with path.open("a", encoding="utf-8") as stream:
            stream.write(f"[{datetime.now(UTC).isoformat(timespec='milliseconds')}] {message}\n")
    except OSError:
        logger.warning("Unable to write Spectra trace %s", path, exc_info=True)


def start_trace(state, code):
    """Create a per-game log with a key for the symbolic country IDs."""
    stamp = datetime.now(UTC).strftime("%Y%m%d-%H%M%S")
    state.spectra_log = LOG_DIR / f"{stamp}-{code}.log"
    names = ", ".join(f"c{x}={c.name}" for x, c in state.map.countries.items())
    write(state.spectra_log, f"Room {code} | Blitz rule {state.blitz_rule}\nCountries: {names}")
