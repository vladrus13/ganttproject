# filter-ai-server

Small HTTP service for GanttProject. The desktop app sends a natural-language
task filter request together with the column list of the `Task` table. The
service asks an LLM through OpenRouter to produce an H2 SQL `WHERE` condition,
checks it, and returns it. The user then sees and can edit the SQL in the app.

## API

`POST /v1/filter/generate` with `Authorization: Bearer <api key>`:

```json
{"query": "overdue tasks with high priority", "dialect": "h2", "table": "Task",
 "columns": [{"name": "completion", "type": "integer", "title": null},
             {"name": "tpc0", "type": "varchar", "title": "Department"}],
 "locale": "en"}
```

- `query`: 1..2000 chars after trim. `dialect`: only `h2`. `columns`: 1..500 items,
  `name` and `type` required, `title` optional (display name of a custom column).
- Success: `200 {"where": "completion < 100 AND end_date < CURRENT_DATE"}`
  (condition only, no `WHERE`).
- Errors: `{"error": "<code>", "message": "..."}` with
  `400 bad_request`, `401 unauthorized`, `422 generation_failed`,
  `502 provider_error`, `504 provider_timeout`.

`GET /healthz` returns `200 {"status": "ok"}` without authentication.

### Safety check

The generated condition is rejected (422) if it is empty, longer than 4000
chars, contains `;`, `--` or `/*`, or contains a forbidden SQL word as a whole
word, case-insensitively (list: `FORBIDDEN_WORDS` in `app/safety.py`). Words
inside string literals also count, so `name LIKE '%select%'` is rejected. This
is acceptable for v1.

## Environment variables

| Variable | Default |
|---|---|
| `OPENROUTER_API_KEY` | required at request time, never logged |
| `OPENROUTER_MODEL` | `deepseek/deepseek-v4.1-flash` |
| `OPENROUTER_BASE_URL` | `https://openrouter.ai/api/v1` |
| `OPENROUTER_TIMEOUT_SECONDS` | `30` |
| `API_KEYS_FILE` | `/etc/filter-ai/keys/keys.json` |
| `PORT` | `8080` (used when running via `python -m uvicorn` as shown below) |

## Key file

`API_KEYS_FILE` is a JSON object mapping client name to key:

```json
{"desktop": "long-random-key", "another-client": "another-random-key"}
```

It is meant to be mounted from a Kubernetes Secret. The file is stat-ed on every
request and re-read when its mtime changes, so keys can be added without a
restart. Logs contain the client name, never the key.

## Logging

One JSON line per request on stdout: timestamp, level, event, client, query,
columns, where or error, status, latency_ms, model, usage (if returned).

## Run locally

```bash
python3.12 -m venv .venv
.venv/bin/pip install -r requirements-dev.txt
echo '{"dev": "dev-key"}' > /tmp/keys.json
API_KEYS_FILE=/tmp/keys.json OPENROUTER_API_KEY=... \
  .venv/bin/python -m uvicorn app.main:app --port ${PORT:-8080} --no-access-log
curl -s localhost:8080/healthz
```

## Tests

```bash
.venv/bin/python -m pytest
```

OpenRouter is mocked with `httpx.MockTransport`; no network calls are made.

## Docker image

```bash
docker build -t filter-ai-server .
docker run --rm -p 8080:8080 -v /path/to/keys.json:/etc/filter-ai/keys/keys.json \
  -e OPENROUTER_API_KEY=... filter-ai-server
```
