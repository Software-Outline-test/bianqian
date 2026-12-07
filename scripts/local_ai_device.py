"""Provision the dedicated emulator via stdin; never put credentials in argv or output."""
import argparse
import json
import subprocess
import sys
import re
import xml.etree.ElementTree as ET
import ssl
import time
import uuid
import httpx
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "server"))
from app.config import load_config


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--adb", required=True)
    parser.add_argument("--serial", default="emulator-5554")
    parser.add_argument("--dismiss-system-dialog", action="store_true")
    parser.add_argument("--check-gateway", action="store_true")
    parser.add_argument("--ca-file")
    args = parser.parse_args()
    if args.check_gateway:
        config = load_config()
        if not config.get("AI_MODEL_API_KEY", "").strip():
            raise SystemExit("Fill AI_MODEL_API_KEY in server/.env before starting the application")
        verify = ssl.create_default_context(cafile=args.ca_file)
        for _ in range(20):
            try:
                with httpx.Client(verify=verify, timeout=2, trust_env=False) as client:
                    response = client.get("https://127.0.0.1:8765/health")
                    if response.status_code == 200 and response.json().get("configured"):
                        print("Local HTTPS gateway passed its verified-certificate readiness check")
                        return
            except (httpx.HTTPError, ValueError):
                pass
            time.sleep(.5)
        raise SystemExit("Local HTTPS gateway did not become ready; inspect work/local-ai/server-error.log")
    if args.dismiss_system_dialog:
        adb = [args.adb, "-s", args.serial]
        nodes = None
        for _ in range(4):
            dumped = subprocess.run([*adb, "shell", "uiautomator", "dump", "/sdcard/notes-ai-system-window.xml"], capture_output=True)
            if dumped.returncode == 0 and b"ERROR" not in dumped.stdout + dumped.stderr:
                try:
                    xml = subprocess.check_output([*adb, "exec-out", "cat", "/sdcard/notes-ai-system-window.xml"])
                    nodes = list(ET.fromstring(xml).iter("node")); break
                except (ET.ParseError, subprocess.CalledProcessError):
                    pass
            time.sleep(.3)
        if nodes is None:
            print("System notice check deferred; if Android displays a legacy-target notice, click OK")
            return
        legacy = any(n.get("resource-id") == "android:id/message" and "older version of Android" in n.get("text", "") for n in nodes)
        if legacy:
            button = next((n for n in nodes if n.get("resource-id") == "android:id/button1" and n.get("text") == "OK"), None)
            if button is not None:
                match = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", button.get("bounds", ""))
                if match:
                    left, top, right, bottom = map(int, match.groups())
                    subprocess.run([*adb, "shell", "input", "tap", str((left+right)//2), str((top+bottom)//2)], check=True)
                    print("Dismissed the dedicated emulator's legacy Android target notice")
        return
    config = load_config()
    token = config.get("AI_GATEWAY_TOKEN", "")
    if not token:
        raise SystemExit("Configure AI_GATEWAY_TOKEN in server/.env first")
    request_id = uuid.uuid4().hex
    payload = json.dumps({"endpoint": "https://127.0.0.1:8765", "token": token,
                          "request_id": request_id}).encode()
    adb = [args.adb, "-s", args.serial]
    subprocess.run([*adb, "shell", "am", "force-stop", "net.micode.notes"], check=True)
    try:
        subprocess.run([*adb, "shell", "run-as", "net.micode.notes", "rm", "-f",
                        "files/ai-local-setup.status"], stdout=subprocess.DEVNULL, check=True)
        # Write only into this debug application's private directory, never public storage.
        subprocess.run([*adb, "shell", "run-as", "net.micode.notes", "sh", "-c",
                        '\"mkdir -p files && cat > files/ai-local-setup.json\"'], input=payload,
                       stdout=subprocess.DEVNULL, check=True)
        subprocess.run([*adb, "shell", "am", "start", "-n",
                        "net.micode.notes/.ui.NotesListActivity", "-f", "0x10008000"],
                       stdout=subprocess.DEVNULL, check=True)
        deadline = time.monotonic() + 20
        while time.monotonic() < deadline:
            response = subprocess.run([*adb, "shell", "run-as", "net.micode.notes", "cat",
                                       "files/ai-local-setup.status"], capture_output=True)
            status = response.stdout.decode(errors="replace").strip()
            if status == request_id:
                print("Application gateway configuration is ready; credentials were not displayed")
                return
            if status == "failed":
                raise SystemExit("Application rejected the local configuration; check service settings")
            time.sleep(.25)
        raise SystemExit("Application configuration timed out; check service settings")
    finally:
        subprocess.run([*adb, "shell", "run-as", "net.micode.notes", "rm", "-f",
                        "files/ai-local-setup.json", "files/ai-local-setup.status"],
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)


if __name__ == "__main__":
    main()
