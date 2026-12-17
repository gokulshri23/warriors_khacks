"""Sends SMS through the gateway phone (Phone D) running the
"SMS Gateway for Android" app in Local Server mode.

Settings come from server/.env (never commit that file):
    GATEWAY_URL=http://<phone-D-ip>:8080
    GATEWAY_USER=<username shown in the app>
    GATEWAY_PASS=<password shown in the app>
If they are missing, SMS is only printed in the terminal (safe for testing).
"""

import base64
import json
import os
import urllib.request
from pathlib import Path


def _load_env():
    env = Path(__file__).parent / ".env"
    if env.exists():
        for line in env.read_text().splitlines():
            if "=" in line and not line.strip().startswith("#"):
                key, value = line.split("=", 1)
                os.environ.setdefault(key.strip(), value.strip())


_load_env()


def send(numbers, text):
    """Send one SMS to every number. Returns a short result string for the incident timeline."""
    if not numbers:
        return "no contacts saved"
    url = os.environ.get("GATEWAY_URL")
    user = os.environ.get("GATEWAY_USER")
    pw = os.environ.get("GATEWAY_PASS")
    if not (url and user and pw):
        print(f"[SMS not sent - gateway not set up] to {numbers}: {text}")
        return f"test mode, not sent ({len(numbers)} contacts)"

    body = json.dumps({"message": text, "phoneNumbers": numbers}).encode()
    req = urllib.request.Request(url.rstrip("/") + "/message", data=body, method="POST")
    req.add_header("Content-Type", "application/json")
    token = base64.b64encode(f"{user}:{pw}".encode()).decode()
    req.add_header("Authorization", f"Basic {token}")
    try:
        with urllib.request.urlopen(req, timeout=10) as resp:
            return f"sent to {len(numbers)} contacts (gateway {resp.status})"
    except Exception as e:
        print("SMS gateway error:", e)
        return f"FAILED: {e}"
