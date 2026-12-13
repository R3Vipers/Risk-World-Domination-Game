"""Append human-readable Spectra traces outside the web server's static root."""
from datetime import datetime, timezone
import logging
from pathlib import Path


LOG_DIR = Path(__file__).resolve().parent.parent / "spectra_logs"


def write(path, message):
    if not path:
        return
    try:
        path = Path(path)
        path.parent.mkdir(parents=True, exist_ok=True)
        with path.open("a", encoding="utf-8") as stream:
            stream.write(f"[{datetime.now(timezone.utc).isoformat(timespec='milliseconds')}] {message}\n")
    except OSError:
        logging.warning("Unable to write Spectra trace %s", path, exc_info=True)


def start_trace(state, code):
    stamp = datetime.now(timezone.utc).strftime("%Y%m%d-%H%M%S")
    state.spectra_log = LOG_DIR / f"{stamp}-{code}.log"
    names = ", ".join(f"c{x}={c.name}" for x, c in state.map.countries.items())
    write(state.spectra_log, f"Room {code} | Blitz rule {state.blitz_rule}\nCountries: {names}")
