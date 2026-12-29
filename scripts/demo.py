"""Submit a synthetic task assignment using only Python's standard library."""
from pathlib import Path
import datetime
import json
import time
import uuid
from functools import lru_cache
from urllib.request import urlopen, Request
from urllib.error import HTTPError, URLError

ROOT = Path(__file__).resolve().parents[1]
CREDENTIALS = dict(line.split("=", 1) for line in (ROOT / ".env").read_text().splitlines()
                   if "=" in line and not line.startswith("#"))
BASE = "http://127.0.0.1:8080"


@lru_cache(maxsize=4)
def token(role):
    key = CREDENTIALS[role + "_TOKEN"]
    request = Request(BASE + "/v1/auth/token", headers={"X-Client-Key": key}, method="POST")
    with urlopen(request, timeout=10) as response:
        return json.load(response)["accessToken"]


def call(method, path, role="PRODUCER", data=None, expected=(200,)):
    headers = {"Content-Type": "application/json"}
    if role:
        headers["Authorization"] = "Bearer " + token(role)
    raw = json.dumps(data).encode() if data is not None else None
    try:
        response = urlopen(Request(BASE + path, raw, headers, method=method), timeout=10)
    except HTTPError as error:
        response = error
    with response:
        payload = response.read()
        if response.status not in expected:
            raise RuntimeError(f"{method} {path} returned {response.status}: {payload[:400]}")
        return response.status, json.loads(payload) if payload else None


def ready():
    for _ in range(90):
        try:
            with urlopen(BASE + "/actuator/health", timeout=3) as response:
                if json.load(response).get("status") == "UP":
                    return
        except (URLError, TimeoutError, ConnectionError):
            pass
        time.sleep(1)
    raise RuntimeError("API not ready. Inspect docker compose logs app")


def assignment(recipient="user-42"):
    return {"eventId": str(uuid.uuid4()), "type": "TASK_ASSIGNED", "recipientId": recipient,
            "taskId": "T-" + uuid.uuid4().hex[:8], "taskTitle": "Review the checkout API",
            "occurredAt": datetime.datetime.now(datetime.timezone.utc).isoformat()}


def wait_for(event, email, timeout=60):
    path = "/v1/events/" + event["eventId"]
    deadline = time.monotonic() + timeout
    last = None
    while time.monotonic() < deadline:
        _, state = call("GET", path)
        progress = (state["publication"], state["inbox"], state["email"])
        if progress != last:
            print(" / ".join(progress))
            last = progress
        if progress[:2] == ("PUBLISHED", "AVAILABLE") and state["email"] in email:
            return state
        time.sleep(0.4)
    raise TimeoutError(f"Timed out waiting for {email}. Last state: {state}")


if __name__ == "__main__":
    ready()
    event = assignment()
    print(call("POST", "/v1/events", data=event, expected=(202,)))
    print(json.dumps(wait_for(event, {"SMTP_ACCEPTED", "SKIPPED"}), indent=2))
    print("Open http://127.0.0.1:8025 to inspect captured email.")
