"""Read the explicitly located local env file, without exporting secrets into os.environ."""
import os
from pathlib import Path
from dotenv import dotenv_values


def load_config(env_file: Path | None = None, environ=None) -> dict[str, str]:
    environment = dict(os.environ if environ is None else environ)
    path = env_file or Path(environment.get("AI_ENV_FILE", Path(__file__).resolve().parents[1] / ".env"))
    local = dotenv_values(path, encoding="utf-8-sig", interpolate=False) if path.is_file() else {}
    return {**{key: value for key, value in local.items() if value is not None}, **environment}
