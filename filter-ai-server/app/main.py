"""FastAPI application."""
import json
import logging
import sys
import time
from datetime import datetime, timezone

import httpx
from fastapi import FastAPI, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse

from . import keys, llm, safety
from .config import load_settings
from .models import GenerateRequest, GenerateResponse

app = FastAPI(title="filter-ai-server", docs_url=None, redoc_url=None, openapi_url=None)
# Tests may set this to an httpx.MockTransport.
app.state.transport = None

logger = logging.getLogger("filter_ai")
logger.setLevel(logging.INFO)
logger.propagate = False


class _StdoutHandler(logging.StreamHandler):
    """Always writes to the current sys.stdout (also under output capture)."""

    def __init__(self) -> None:
        super().__init__()

    @property
    def stream(self):  # type: ignore[override]
        return sys.stdout

    @stream.setter
    def stream(self, value) -> None:
        pass


if not logger.handlers:
    _handler = _StdoutHandler()
    _handler.setFormatter(logging.Formatter("%(message)s"))
    logger.addHandler(_handler)


def log_event(level: str, event: str, **fields: object) -> None:
    record = {"timestamp": datetime.now(timezone.utc).isoformat(), "level": level, "event": event}
    record.update(fields)
    logger.log(getattr(logging, level.upper()), json.dumps(record, ensure_ascii=False, default=str))


def error_response(status: int, code: str, message: str) -> JSONResponse:
    return JSONResponse(status_code=status, content={"error": code, "message": message})


@app.exception_handler(RequestValidationError)
async def validation_handler(request: Request, exc: RequestValidationError) -> JSONResponse:
    request.state.error_code = "bad_request"
    first = exc.errors()[0] if exc.errors() else {}
    loc = ".".join(str(p) for p in first.get("loc", ()) if p != "body")
    message = f"{loc}: {first.get('msg', 'invalid request')}" if loc else "invalid request"
    return error_response(400, "bad_request", message)


@app.get("/healthz")
async def healthz() -> dict[str, str]:
    return {"status": "ok"}


def _bearer(request: Request) -> str:
    header = request.headers.get("authorization", "")
    scheme, _, token = header.partition(" ")
    return token.strip() if scheme.lower() == "bearer" else ""


@app.post("/v1/filter/generate", response_model=GenerateResponse)
async def generate(request: Request) -> JSONResponse:
    started = time.monotonic()
    settings = load_settings()
    fields: dict[str, object] = {"model": settings.model}

    def finish(status: int, code: str | None, message: str = "", where: str | None = None):
        fields.update(status=status, latency_ms=int((time.monotonic() - started) * 1000))
        if code:
            fields["error"] = code
        if where is not None:
            fields["where"] = where
        log_event("info" if status < 400 else "warning", "filter_generate", **fields)
        if code:
            return error_response(status, code, message)
        return JSONResponse(status_code=200, content={"where": where})

    client = keys.authenticate(settings.api_keys_file, _bearer(request)) if _bearer(request) else None
    fields["client"] = client
    if client is None:
        return finish(401, "unauthorized", "missing or unknown API key")

    try:
        req = GenerateRequest.model_validate(await request.json())
    except Exception as e:  # invalid JSON or schema
        msg = "invalid request body"
        if hasattr(e, "errors"):
            first = e.errors()[0]
            loc = ".".join(str(p) for p in first.get("loc", ()))
            msg = f"{loc}: {first.get('msg')}" if loc else first.get("msg", msg)
        return finish(400, "bad_request", msg)
    fields.update(query=req.query, columns=len(req.columns))

    if not settings.openrouter_api_key:
        return finish(502, "provider_error", "provider is not configured")
    try:
        result = await llm.generate_where(settings, req, app.state.transport)
    except llm.ProviderTimeout:
        return finish(504, "provider_timeout", "the model provider timed out")
    except llm.ProviderError as e:
        return finish(502, "provider_error", str(e))

    if result.usage:
        fields["usage"] = result.usage
    reason = safety.check_condition(result.where)
    if reason:
        fields["rejected_where"] = result.where[: safety.MAX_LENGTH]
        return finish(422, "generation_failed", f"could not produce a usable condition ({reason})")
    return finish(200, None, where=result.where)
