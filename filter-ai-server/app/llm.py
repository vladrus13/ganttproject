"""OpenRouter client and model-output cleanup."""
import json
import re
from dataclasses import dataclass, field

import httpx

from .config import Settings
from .models import GenerateRequest


class ProviderError(Exception):
    pass


class ProviderTimeout(Exception):
    pass


@dataclass
class LlmResult:
    where: str
    usage: dict = field(default_factory=dict)


# Meaning of the standard GanttProject task columns. The client sends only names and types for them, while custom
# columns come with user-given titles; without these descriptions the model prefers a custom column whose title
# happens to match the request (e.g. a text column titled "Progress") over the real built-in one.
BUILTIN_COLUMNS = {
    "num": "task ID shown in the table",
    "name": "task name",
    "color": "task bar color",
    "shape": "task bar fill pattern",
    "is_critical": "task is on the critical path",
    "is_milestone": "task is a milestone",
    "is_project_task": "task is a project (summary) task",
    "start_date": "task start date",
    "end_date": "task end date",
    "duration": "task duration in working days",
    "completion": "task progress (percent complete), 0 to 100",
    "earliest_start_date": "earliest start date constraint",
    "priority": "task priority as a string: '3' lowest, '0' low, '1' normal, '2' high, '4' highest",
    "web_link": "web link attached to the task",
    "cost_manual_value": "manually entered task cost",
    "is_cost_calculated": "task cost is calculated from resources",
    "notes": "task notes",
    "cost": "task cost",
}


def build_system_prompt(req: GenerateRequest) -> str:
    lines = []
    for c in req.columns:
        if c.title:
            meaning = f' -- custom column, user-defined title "{c.title}"'
        elif c.name.lower() in BUILTIN_COLUMNS:
            meaning = f" -- built-in: {BUILTIN_COLUMNS[c.name.lower()]}"
        else:
            meaning = ""
        lines.append(f"- {c.name} ({c.type}){meaning}")
    columns = "\n".join(lines)
    locale = f"The user writes in locale '{req.locale}'. " if req.locale else ""
    return (
        "You translate natural-language task filters into an SQL condition for the "
        "H2 database (H2 SQL dialect).\n"
        f"The data is a single table named {req.table}, one row per project task. "
        "Available columns:\n"
        f"{columns}\n\n"
        "Rules:\n"
        "- Use only the columns listed above. Reference every column by its name; "
        "for custom columns a title only explains the meaning, never use it as an identifier.\n"
        "- Standard task attributes (progress, dates, duration, cost, priority, milestone, "
        "critical path, name, notes) always come from the built-in columns, even when a custom "
        "column has a similar title. Use a custom column only when the request clearly refers "
        "to that column by its title or to data that no built-in column holds.\n"
        "- Do not CAST a text column to compare it as a number or date unless the request "
        "explicitly refers to that custom column.\n"
        "- Dates are SQL DATE; use CURRENT_DATE for today and H2 date functions "
        "such as DATEADD or DATEDIFF when needed.\n"
        "- Boolean columns are BOOLEAN (use TRUE/FALSE).\n"
        "- Use case-insensitive matching (LOWER(col) LIKE ...) for text searches.\n"
        "- Output ONLY the condition that goes after WHERE: no SELECT, no WHERE keyword, "
        "no semicolon, no comments, no subqueries, no explanations.\n"
        f"{locale}"
        'Respond with a JSON object of the form {"where": "<condition>"} and nothing else.'
    )


_FENCE_RE = re.compile(r"^```[A-Za-z]*\s*\n?(.*?)\n?```$", re.DOTALL)
_WHERE_RE = re.compile(r"^\s*WHERE\b\s*", re.IGNORECASE)


def clean_condition(text: str) -> str:
    text = text.strip()
    fence = _FENCE_RE.match(text)
    if fence:
        text = fence.group(1).strip()
    text = _WHERE_RE.sub("", text)
    return text.rstrip(" \t\r\n;").strip()


def extract_where(content: str) -> str:
    """Pull the condition out of the model message (JSON preferred, raw tolerated)."""
    text = content.strip()
    fence = _FENCE_RE.match(text)
    if fence:
        text = fence.group(1).strip()
    try:
        data = json.loads(text)
    except ValueError:
        return clean_condition(text)
    if isinstance(data, dict) and isinstance(data.get("where"), str):
        return clean_condition(data["where"])
    if isinstance(data, str):
        return clean_condition(data)
    return ""


async def generate_where(
    settings: Settings, req: GenerateRequest, transport: httpx.AsyncBaseTransport | None = None
) -> LlmResult:
    payload = {
        "model": settings.model,
        "temperature": 0,
        "response_format": {"type": "json_object"},
        "messages": [
            {"role": "system", "content": build_system_prompt(req)},
            {"role": "user", "content": req.query},
        ],
    }
    headers = {"Authorization": f"Bearer {settings.openrouter_api_key}"}
    try:
        async with httpx.AsyncClient(timeout=settings.timeout_seconds, transport=transport) as client:
            resp = await client.post(
                f"{settings.base_url}/chat/completions", json=payload, headers=headers
            )
    except httpx.TimeoutException as e:
        raise ProviderTimeout("OpenRouter request timed out") from e
    except httpx.HTTPError as e:
        raise ProviderError(f"OpenRouter request failed: {type(e).__name__}") from e
    if resp.status_code != 200:
        raise ProviderError(f"OpenRouter returned HTTP {resp.status_code}")
    try:
        data = resp.json()
        content = data["choices"][0]["message"]["content"]
    except (ValueError, KeyError, IndexError, TypeError) as e:
        raise ProviderError("unexpected OpenRouter payload") from e
    if not isinstance(content, str):
        raise ProviderError("unexpected OpenRouter payload")
    usage = data.get("usage") if isinstance(data.get("usage"), dict) else {}
    return LlmResult(where=extract_where(content), usage=usage)
