"""Verify the default local stack and its quota. Creates one mention for user-42."""
from concurrent.futures import ThreadPoolExecutor
import time
from urllib.request import Request, urlopen
from urllib.error import HTTPError
from demo import ready, assignment, call, wait_for, token, BASE


def check():
    ready()
    bad = token("PRODUCER").split(".")
    bad[2] = ("Z" if bad[2][0] != "Z" else "Y") + bad[2][1:]
    try:
        urlopen(Request(BASE + "/v1/me/inbox", headers={"Authorization": "Bearer " + ".".join(bad)}))
        raise AssertionError("Invalid JWT allowed")
    except HTTPError as e:
        assert e.code == 401, e.code
    event = dict(assignment(), type="COMMENT_MENTIONED")
    call("POST", "/v1/events", data=event, expected=(202,))
    wait_for(event, {"SMTP_ACCEPTED"})
    print("PASS invalid token rejected and comment mention delivered")

    def replay(_):
        return call("POST", "/v1/events", data=event, expected=(200, 429))[0]

    time.sleep(1.1)
    with ThreadPoolExecutor(max_workers=16) as pool:
        results = list(pool.map(replay, range(80)))
    print("Accepted replays", results.count(200), "throttled", results.count(429))
    assert 429 in results, "Run on the default 50/s quota and a quiet machine"
    time.sleep(1.1)
    assert replay(0) == 200
    print("PASS quota window recovered")


if __name__ == "__main__":
    check()
