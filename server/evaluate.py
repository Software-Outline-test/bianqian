"""Validate synthetic fixtures by default. Network calls require explicit --live."""
import argparse
from collections import Counter
import json
import os
from pathlib import Path
import time
import uuid
import ssl
import httpx
from app.config import load_config
from app.prompts import PROMPT_VERSION
from app.schemas import TransformRequest, TransformResponse, validate_result
from evaluation_cases import build_cases


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--live", action="store_true", help="Call the configured gateway; may incur fees")
    parser.add_argument("--limit", type=int, default=40)
    parser.add_argument("--output", default="evaluation-report.json")
    parser.add_argument("--gateway", default="")
    parser.add_argument("--model", default=None)
    parser.add_argument("--ca-file", default=None, help="Explicit local test CA; certificate verification stays enabled")
    args = parser.parse_args()
    cases = build_cases()
    counts = Counter(case["category"] for case in cases)
    assert len(cases) >= 40 and all(counts.get(category, 0) >= 10 for category in ("notes", "ocr", "meeting", "tasks"))
    for case in cases:
        TransformRequest.model_validate({"request_id": str(uuid.uuid4()), **case["request"]})
    print(json.dumps({"fixtures": len(cases), "categories": dict(counts), "network_enabled": args.live}, ensure_ascii=False))
    if not args.live:
        return
    if not 1 <= args.limit <= len(cases):
        parser.error("--limit must be between 1 and the number of fixtures")
    config = load_config()
    endpoint = args.gateway or os.environ.get("AI_EVAL_GATEWAY", "")
    token = os.environ.get("AI_EVAL_TOKEN", "") or config.get("AI_GATEWAY_TOKEN", "")
    if not endpoint.startswith("https://") or not token:
        parser.error("Set AI_EVAL_GATEWAY (HTTPS) and AI_EVAL_TOKEN before live evaluation")
    report = {"status": "requires_human_review", "prompt_version": PROMPT_VERSION, "model": args.model, "cases": []}
    verify = ssl.create_default_context(cafile=args.ca_file) if args.ca_file else True
    with httpx.Client(timeout=35, follow_redirects=False, verify=verify, trust_env=False) as client:
        for case in cases[:args.limit]:
            request = TransformRequest.model_validate({"request_id": str(uuid.uuid4()), **case["request"], "model": args.model})
            started = time.monotonic()
            response = client.post(endpoint.rstrip("/") + "/v1/notes/transform", json=request.model_dump(),
                                   headers={"Authorization": "Bearer " + token})
            entry = {"id": case["id"], "category": case["category"], "expected_facts": case["expected_facts"],
                     "source": case["request"]["source"],
                     "expected_tasks": case["expected_tasks"], "elapsed_ms": int((time.monotonic() - started) * 1000),
                     "http_status": response.status_code, "human_review": None}
            if response.status_code == 200:
                result = TransformResponse.model_validate(response.json())
                if result.request_id != request.request_id:
                    raise ValueError("Mismatched evaluation response")
                validate_result(result, request)
                entry["output"] = result.model_dump()
            else:
                entry["error_code"] = response.json().get("code", "UNKNOWN")
            report["cases"].append(entry)
            Path(args.output).write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
            if response.status_code != 200:
                print("Stopped after a gateway failure; inspect the report before spending more quota.")
                break
            print(f"{case['id']}: HTTP 200, {entry['elapsed_ms']} ms", flush=True)


if __name__ == "__main__":
    main()
