"""Create a private per-checkout config; never display credentials or overwrite a user's key."""
import argparse
import re
import secrets
import sys
from pathlib import Path


def initialize(root: Path) -> bool:
    target = root / "server" / ".env"
    text = target.read_text(encoding="utf-8-sig") if target.exists() else (root / "server" / ".env.example").read_text(encoding="utf-8-sig")
    pattern = r"(?m)^\s*(?:export\s+)?AI_GATEWAY_TOKEN\s*=([^\r\n]*)"
    match = re.search(pattern, text)
    value = match.group(1).split("#", 1)[0].strip().strip("\"'") if match else ""
    changed = not target.exists()
    if not value:
        assignment = "AI_GATEWAY_TOKEN=" + secrets.token_urlsafe(32)
        text = re.sub(pattern, lambda _: assignment, text, count=1) if match else text.rstrip() + "\n" + assignment + "\n"
        changed = True
    if changed:
        target.write_text(text, encoding="utf-8")
    return changed


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[1])
    parser.add_argument("--check-key", action="store_true")
    args = parser.parse_args()
    if args.check_key:
        sys.path.insert(0, str(args.root.resolve() / "server"))
        from app.config import load_config
        raise SystemExit(0 if load_config(env_file=args.root.resolve() / "server/.env").get("AI_MODEL_API_KEY", "").strip() else 2)
    initialize(args.root.resolve())
    print("Private server/.env is ready. Set your own AI_MODEL_API_KEY; credentials were not displayed.")
