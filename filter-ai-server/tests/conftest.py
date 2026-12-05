import json
import os

import httpx
import pytest
from fastapi.testclient import TestClient

from app.main import app

GOOD_KEY = "test-key-123"


@pytest.fixture
def keys_file(tmp_path, monkeypatch):
    path = tmp_path / "keys.json"
    path.write_text(json.dumps({"desktop": GOOD_KEY}))
    monkeypatch.setenv("API_KEYS_FILE", str(path))
    monkeypatch.setenv("OPENROUTER_API_KEY", "or-secret")
    monkeypatch.setenv("OPENROUTER_BASE_URL", "http://openrouter.test/api/v1")
    return path


@pytest.fixture
def provider(keys_file):
    """Configure the mocked provider: set provider.handler to a callable."""
    class Provider:
        requests: list[httpx.Request] = []
        handler = None

    p = Provider()
    p.requests = []

    def dispatch(request: httpx.Request) -> httpx.Response:
        p.requests.append(request)
        return p.handler(request)

    app.state.transport = httpx.MockTransport(dispatch)
    yield p
    app.state.transport = None


def make_reply(content, usage=None):
    body = {"choices": [{"message": {"content": content}}]}
    if usage:
        body["usage"] = usage
    return lambda request: httpx.Response(200, json=body)


@pytest.fixture
def client():
    return TestClient(app)


@pytest.fixture
def valid_body():
    return {
        "query": "overdue tasks",
        "dialect": "h2",
        "table": "Task",
        "columns": [
            {"name": "completion", "type": "integer", "title": None},
            {"name": "tpc0", "type": "varchar", "title": "Department"},
        ],
        "locale": "en",
    }


@pytest.fixture
def auth():
    return {"Authorization": f"Bearer {GOOD_KEY}"}
