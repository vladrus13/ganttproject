"""Safety check for generated conditions.

Words inside string literals still count (e.g. name LIKE '%select%' is
rejected). This is acceptable for v1.
"""
import re

MAX_LENGTH = 4000

FORBIDDEN_WORDS = (
    "SELECT", "INSERT", "UPDATE", "DELETE", "MERGE", "DROP", "ALTER", "CREATE",
    "TRUNCATE", "GRANT", "REVOKE", "CALL", "EXECUTE", "RUNSCRIPT", "SCRIPT",
    "SHUTDOWN", "BACKUP", "SET", "FILE_READ", "FILE_WRITE", "CSVREAD",
    "CSVWRITE", "LINK_SCHEMA", "LOAD_EXTENSION",
)

_FORBIDDEN_RE = re.compile(
    r"(?<![A-Za-z0-9_])(?:" + "|".join(FORBIDDEN_WORDS) + r")(?![A-Za-z0-9_])",
    re.IGNORECASE,
)


def check_condition(where: str) -> str | None:
    """Return a rejection reason, or None if the condition is acceptable."""
    if not where.strip():
        return "empty condition"
    if len(where) > MAX_LENGTH:
        return "condition too long"
    if ";" in where:
        return "semicolon not allowed"
    if "--" in where or "/*" in where or "*/" in where:
        return "comments not allowed"
    match = _FORBIDDEN_RE.search(where)
    if match:
        return f"forbidden keyword: {match.group(0).upper()}"
    return None
