# filter-ai-server

Small Kotlin/Ktor HTTP service for GanttProject. The desktop app sends a natural-language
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
  `400 bad_request`, `401 unauthorized`, `422 generation_failed`, `429 rate_limited`,
  `502 provider_error`, `504 provider_timeout`.

`GET /healthz` returns `200 {"status": "ok"}` without authentication.

### Rate limits

Each client (API key) may send at most `RATE_LIMIT_PER_MINUTE` requests in any
60 seconds and `RATE_LIMIT_PER_DAY` in any 24 hours (sliding windows). Only valid
requests count, since only they reach the provider. Over the limit the service
answers `429 rate_limited` with a `Retry-After` header (seconds) and a message
such as `limit of 10 requests per minute reached, retry in 40 s`. Counters are kept
in memory and reset on restart; with several replicas each counts on its own.
A spending cap belongs on the OpenRouter key itself.

### Safety check

The generated condition is rejected (422) if it is empty, longer than 4000
chars, contains `;`, `--` or `/*`, or contains a forbidden SQL word as a whole
word, case-insensitively (list: `FORBIDDEN_WORDS` in `Safety.kt`). Words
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
| `RATE_LIMIT_PER_MINUTE` | `10` (0 switches it off) |
| `RATE_LIMIT_PER_DAY` | `300` (0 switches it off) |
| `PORT` | `8080` |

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
columns, where or error, status, latency_ms, model, usage (if returned),
rate_limit (`minute` or `day`, for refused requests).

## Build and run locally

The service is a standalone Gradle build (JDK 21), not part of the GanttProject build.

```bash
./gradlew test
echo '{"dev": "dev-key"}' > /tmp/keys.json
API_KEYS_FILE=/tmp/keys.json OPENROUTER_API_KEY=... ./gradlew run
curl -s localhost:8080/healthz
```

OpenRouter is mocked with Ktor `MockEngine` in tests; no network calls are made.

## Container image

The image is built with [Jib](https://github.com/GoogleContainerTools/jib), without a Dockerfile.
Base `eclipse-temurin:21-jre`, platform `linux/amd64`, user `10001:10001`, port 8080.

```bash
./gradlew jibDockerBuild                                   # local image filter-ai-server:<version>
./gradlew jib -Djib.to.image=<registry>/filter-ai:<tag>    # build and push to a registry
docker run --rm -p 8080:8080 -v /path/to/keys:/etc/filter-ai/keys:ro \
  -e OPENROUTER_API_KEY=... filter-ai-server:0.2.0
```

`jib` pushes with the Docker credential helpers, so log in to the registry first
(for ECR: `aws ecr get-login-password | docker login --username AWS --password-stdin <registry>`).
