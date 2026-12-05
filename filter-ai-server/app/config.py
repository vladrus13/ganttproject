"""Environment-based configuration, read lazily so tests can change it."""
import os
from dataclasses import dataclass


@dataclass(frozen=True)
class Settings:
    openrouter_api_key: str
    model: str
    base_url: str
    timeout_seconds: float
    api_keys_file: str


def load_settings() -> Settings:
    return Settings(
        openrouter_api_key=os.environ.get("OPENROUTER_API_KEY", ""),
        model=os.environ.get("OPENROUTER_MODEL", "deepseek/deepseek-v4.1-flash"),
        base_url=os.environ.get("OPENROUTER_BASE_URL", "https://openrouter.ai/api/v1").rstrip("/"),
        timeout_seconds=float(os.environ.get("OPENROUTER_TIMEOUT_SECONDS", "30")),
        api_keys_file=os.environ.get("API_KEYS_FILE", "/etc/filter-ai/keys/keys.json"),
    )
