"""Client API keys loaded from a JSON file, reloaded when its mtime changes."""
import hmac
import json
import logging
import os
import threading

log = logging.getLogger("filter_ai")

_lock = threading.Lock()
_cache: dict[str, object] = {"path": None, "mtime": None, "keys": {}}


def _load(path: str) -> dict[str, str]:
    with open(path, encoding="utf-8") as f:
        data = json.load(f)
    if not isinstance(data, dict):
        raise ValueError("keys file must be a JSON object")
    return {str(name): str(key) for name, key in data.items() if key}


def get_keys(path: str) -> dict[str, str]:
    """Return name->key map; os.stat follows symlinks, so Secret swaps are seen."""
    try:
        mtime = os.stat(path).st_mtime_ns
    except OSError:
        return {}
    with _lock:
        if _cache["path"] == path and _cache["mtime"] == mtime:
            return _cache["keys"]  # type: ignore[return-value]
        try:
            keys = _load(path)
        except (OSError, ValueError):
            log.error("failed to read API keys file")
            return _cache["keys"] if _cache["path"] == path else {}  # type: ignore[return-value]
        _cache.update(path=path, mtime=mtime, keys=keys)
        return keys


def authenticate(path: str, presented: str) -> str | None:
    """Return the client name for a valid key, else None."""
    found: str | None = None
    for name, key in get_keys(path).items():
        if hmac.compare_digest(key.encode(), presented.encode()):
            found = name
    return found
