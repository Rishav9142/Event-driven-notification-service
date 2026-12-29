"""Integration checks against a local, disposable NotifyFlow demo stack."""
from concurrent.futures import ThreadPoolExecutor
from urllib.request import urlopen
import json

from demo import ready, assignment, call, wait_for


def verify():
    ready()
    event = assignment()
    path = "/v1/events/" + event["eventId"]
    call("GET", path, None, expected=(401,))
    call("POST", "/v1/events", "RECIPIENT", event, (403,))
    call("POST", "/v1/events", data=dict(event, taskTitle=" "), expected=(400,))
    call("POST", "/v1/events", data=dict(event, recipientId="unknown"), expected=(400,))
    call("POST", "/v1/events", data=dict(event, email="bad"), expected=(400,))
    print("PASS authentication, roles and request validation")

    original = call("GET", "/v1/me/preferences", "RECIPIENT")[1]
    try:
        def preference(enabled):
            call("PUT", "/v1/me/preferences", "RECIPIENT", {"emailEnabled": enabled})

        preference(True)

        def post(_):
            return call("POST", "/v1/events", data=event, expected=(200, 202))[0]

        with ThreadPoolExecutor(max_workers=10) as pool:
            codes = list(pool.map(post, range(10)))
        assert codes.count(202) == 1 and codes.count(200) == 9, codes
        call("POST", "/v1/events", data=dict(event, taskTitle="Changed"), expected=(409,))
        state = wait_for(event, {"SMTP_ACCEPTED"})
        assert len(state["attempts"]) == 1
        with urlopen("http://127.0.0.1:8025/api/v1/messages", timeout=5) as response:
            matches = [m for m in json.load(response)["messages"] if event["taskId"] in m["Subject"]]
            assert len(matches) == 1, "Expected one captured email"
        print("PASS 10 concurrent requests, one acceptance, one captured message and 409 on conflict")

        def items():
            return [item for item in call("GET", "/v1/me/inbox", "RECIPIENT")[1]["items"]
                    if item["eventId"] == event["eventId"]]

        assert len(items()) == 1
        read = "/v1/me/inbox/" + items()[0]["id"] + "/read"
        call("PUT", read, "SECOND", expected=(404,))
        call("PUT", read, "RECIPIENT", expected=(204,))
        seen = items()[0]["readAt"]
        call("PUT", read, "RECIPIENT", expected=(204,))
        assert seen and items()[0]["readAt"] == seen
        unread = call("GET", "/v1/me/inbox?unread=true", "RECIPIENT")[1]["items"]
        assert not any(item["eventId"] == event["eventId"] for item in unread)
        print("PASS inbox ownership, repeat mark-read and unread filter")

        retry = "/v1/admin/email/" + state["jobId"] + "/retry"
        call("POST", retry, "RECIPIENT", {"reason": "Test"}, (403,))
        call("POST", retry, "OPERATOR", {"reason": "Test"}, (409,))
        preference(False)
        muted = assignment()
        call("POST", "/v1/events", data=muted, expected=(202,))
        preference(True)
        assert wait_for(muted, {"SKIPPED"})["attempts"] == []
        assert call("POST", "/v1/events", data=muted)[1]["email"] == "SKIPPED"
        print("PASS retry guard, opt-out snapshot and idempotent replay")
    finally:
        call("PUT", "/v1/me/preferences", "RECIPIENT", original)


if __name__ == "__main__":
    verify()
