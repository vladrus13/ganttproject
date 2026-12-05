import json
import os

import httpx

from .conftest import GOOD_KEY, make_reply

URL = "/v1/filter/generate"


def where_reply(where):
    return make_reply(json.dumps({"where": where}))


def test_healthz(client):
    r = client.get("/healthz")
    assert r.status_code == 200 and r.json() == {"status": "ok"}


def test_auth_missing(client, provider, valid_body):
    r = client.post(URL, json=valid_body)
    assert r.status_code == 401
    assert r.json()["error"] == "unauthorized"


def test_auth_wrong(client, provider, valid_body):
    r = client.post(URL, json=valid_body, headers={"Authorization": "Bearer nope"})
    assert r.status_code == 401
    assert set(r.json()) == {"error", "message"}


def test_auth_right_and_happy_path(client, provider, valid_body, auth):
    provider.handler = where_reply("completion < 100 AND end_date < CURRENT_DATE")
    r = client.post(URL, json=valid_body, headers=auth)
    assert r.status_code == 200
    assert r.json() == {"where": "completion < 100 AND end_date < CURRENT_DATE"}
    sent = json.loads(provider.requests[0].content)
    assert sent["temperature"] == 0
    assert "tpc0" in sent["messages"][0]["content"]
    assert "Department" in sent["messages"][0]["content"]
    assert sent["messages"][1]["content"] == "overdue tasks"
    assert provider.requests[0].headers["authorization"] == "Bearer or-secret"


def test_key_file_reload(client, provider, valid_body, keys_file):
    provider.handler = where_reply("completion = 0")
    new_key = {"Authorization": "Bearer second-key"}
    assert client.post(URL, json=valid_body, headers=new_key).status_code == 401
    keys_file.write_text(json.dumps({"desktop": GOOD_KEY, "other": "second-key"}))
    st = keys_file.stat()
    os.utime(keys_file, ns=(st.st_atime_ns, st.st_mtime_ns + 5_000_000_000))
    assert client.post(URL, json=valid_body, headers=new_key).status_code == 200


def test_validation_shape(client, provider, valid_body, auth):
    for mutate in (
        lambda b: b.update(query="   "),
        lambda b: b.update(dialect="postgres"),
        lambda b: b.update(columns=[]),
        lambda b: b.update(query="x" * 2001),
        lambda b: b["columns"][0].pop("type"),
        lambda b: b.pop("table"),
    ):
        body = json.loads(json.dumps(valid_body))
        mutate(body)
        r = client.post(URL, json=body, headers=auth)
        assert r.status_code == 400, body
        assert r.json()["error"] == "bad_request" and "message" in r.json()
    r = client.post(URL, content="not json", headers={**auth, "Content-Type": "application/json"})
    assert r.status_code == 400 and r.json()["error"] == "bad_request"


def test_output_cleaning(client, provider, valid_body, auth):
    for raw, expected in [
        ('```json\n{"where": "completion = 100"}\n```', "completion = 100"),
        ('{"where": "WHERE completion = 100;  "}', "completion = 100"),
        ("```sql\nWHERE completion = 100;\n```", "completion = 100"),
        ("where completion = 100", "completion = 100"),
    ]:
        provider.handler = make_reply(raw)
        r = client.post(URL, json=valid_body, headers=auth)
        assert r.status_code == 200, raw
        assert r.json()["where"] == expected


def test_safety_rejections(client, provider, valid_body, auth):
    for bad in [
        "completion = 1; DROP TABLE Task",
        "completion = 1 -- x",
        "completion = 1 /* x */",
        "id IN (SELECT id FROM Task)",
        "name = CSVREAD('x')",
        "x" * 4001,
        "",
        "   ",
    ]:
        provider.handler = where_reply(bad)
        r = client.post(URL, json=valid_body, headers=auth)
        assert r.status_code == 422, bad
        assert r.json()["error"] == "generation_failed"


def test_safety_whole_word_only(client, provider, valid_body, auth):
    provider.handler = where_reply("name LIKE '%offset%' AND completion = 1")
    assert client.post(URL, json=valid_body, headers=auth).status_code == 200


def test_provider_http_error(client, provider, valid_body, auth):
    provider.handler = lambda req: httpx.Response(500, json={"error": "boom"})
    r = client.post(URL, json=valid_body, headers=auth)
    assert r.status_code == 502 and r.json()["error"] == "provider_error"


def test_provider_bad_payload(client, provider, valid_body, auth):
    provider.handler = lambda req: httpx.Response(200, json={"nothing": 1})
    r = client.post(URL, json=valid_body, headers=auth)
    assert r.status_code == 502


def test_provider_timeout(client, provider, valid_body, auth):
    def boom(req):
        raise httpx.ReadTimeout("slow", request=req)

    provider.handler = boom
    r = client.post(URL, json=valid_body, headers=auth)
    assert r.status_code == 504 and r.json()["error"] == "provider_timeout"


def test_log_has_no_secrets(client, provider, valid_body, auth, capsys):
    provider.handler = make_reply(json.dumps({"where": "completion = 1"}), usage={"total_tokens": 5})
    client.post(URL, json=valid_body, headers=auth)
    out = capsys.readouterr().out
    line = json.loads(out.strip().splitlines()[-1])
    assert line["client"] == "desktop" and line["status"] == 200 and line["columns"] == 2
    assert line["usage"] == {"total_tokens": 5}
    assert GOOD_KEY not in out and "or-secret" not in out


def test_prompt_describes_builtin_columns_and_prefers_them():
    from app.llm import build_system_prompt
    from app.models import GenerateRequest

    req = GenerateRequest(
        query="tasks with progress over 60 percent",
        dialect="h2",
        table="Task",
        columns=[
            {"name": "completion", "type": "integer"},
            {"name": "tpc1", "type": "varchar", "title": "Progress"},
        ],
    )
    prompt = build_system_prompt(req)
    assert "completion (integer) -- built-in: task progress" in prompt
    assert 'tpc1 (varchar) -- custom column, user-defined title "Progress"' in prompt
    assert "always come from the built-in columns" in prompt
