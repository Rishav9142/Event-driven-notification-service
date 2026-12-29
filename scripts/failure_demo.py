"""Exercise email outage recovery on a local Compose demo."""
import subprocess
from demo import assignment, call, wait_for, ROOT
from demo import ready


def compose(action):
    subprocess.run(["docker", "compose", action, "mailpit"], cwd=ROOT, check=True)


def exercise(stop, start):
    ready()
    if not call("GET", "/v1/me/preferences", "RECIPIENT")[1]["emailEnabled"]:
        raise RuntimeError("Enable email for user-42 before this demo")
    event = assignment()
    print("Taking Mailpit offline for task", event["taskId"])
    stop()
    try:
        call("POST", "/v1/events", data=event, expected=(202,))
        state = wait_for(event, {"RETRY_WAIT"})
        print("Inbox available. Next email attempt due", state["nextTryAt"])
        call("POST", "/v1/events", data=event, expected=(200,))
    finally:
        start()
    final = wait_for(event, {"SMTP_ACCEPTED"}, timeout=100)
    assert len(final["attempts"]) >= 2
    print("PASS same job recovered:", [a["outcome"] for a in final["attempts"]])


if __name__ == "__main__":
    exercise(lambda: compose("stop"), lambda: compose("start"))
