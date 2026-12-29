"""Verify Redis downtime does not create unmetered writes or break the saved inbox."""
import subprocess
import time
from demo import ROOT, assignment, call, ready, wait_for


def redis(action):
    subprocess.run(["docker", "compose", action, "redis"], cwd=ROOT, check=True)


def exercise(pause, resume):
    ready()
    event = assignment()
    pause()
    try:
        call("POST", "/v1/events", data=event, expected=(503,))
        call("GET", "/v1/events/" + event["eventId"], expected=(404,))
        call("GET", "/v1/me/inbox", "RECIPIENT")
    finally:
        resume()
    time.sleep(3)
    call("POST", "/v1/events", data=event, expected=(202,))
    wait_for(event, {"SMTP_ACCEPTED", "SKIPPED"})
    print("PASS outage blocked intake, preserved reads, then recovered")


if __name__ == "__main__":
    exercise(lambda: redis("pause"), lambda: redis("unpause"))
