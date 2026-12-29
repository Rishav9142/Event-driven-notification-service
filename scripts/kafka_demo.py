"""Pause the local Compose broker long enough to force a publish timeout."""
import subprocess
import time
from demo import ROOT, assignment, call, ready, wait_for


def broker(action):
    subprocess.run(["docker", "compose", action, "kafka"], cwd=ROOT, check=True)


def exercise(pause, resume):
    ready()
    event = assignment()
    path = "/v1/events/" + event["eventId"]
    pause()
    try:
        print(call("POST", "/v1/events", data=event, expected=(202,)))
        time.sleep(15)
        status = call("GET", path)[1]
        print("While broker is paused:", status["publication"])
        assert status["publication"] == "QUEUED"
    finally:
        resume()
    state = wait_for(event, {"SMTP_ACCEPTED", "SKIPPED"}, timeout=90)
    print("PASS recovered after", state["publishAttempts"], "publish attempts")


if __name__ == "__main__":
    exercise(lambda: broker("pause"), lambda: broker("unpause"))
