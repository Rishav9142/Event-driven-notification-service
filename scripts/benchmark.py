"""Small, fixed-rate local end-to-end check. Run on a quiet disposable stack."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import math
import json
from collections import Counter
from urllib.request import urlopen
from time import monotonic, sleep
from demo import assignment, call, ready


def run(count, rate):
    ready()
    events = [assignment() for _ in range(count)]
    batch = events[0]["eventId"][:12]
    for i, event in enumerate(events):
        event["taskId"] = f"B-{batch}-{i}"

    def submit(event):
        start = monotonic()
        call("POST", "/v1/events", data=event, expected=(202,))
        return (monotonic() - start) * 1000

    with ThreadPoolExecutor(max_workers=10) as pool:
        start = monotonic()
        results = []
        for i, event in enumerate(events):
            sleep(max(0, start + i / rate - monotonic()))
            results.append(pool.submit(submit, event))
        times = sorted(f.result() for f in results)
    print(f"{count} accepted in {monotonic() - start:.2f}s, HTTP p95 {times[math.ceil(.95 * count)-1]:.1f} ms")

    pending = {e["eventId"] for e in events}
    deadline = monotonic() + 120
    while pending and monotonic() < deadline:
        for event_id in list(pending):
            _, state = call("GET", "/v1/events/" + event_id)
            if state["inbox"] == "AVAILABLE" and state["email"] == "SMTP_ACCEPTED":
                if len(state["attempts"]) != 1:
                    raise RuntimeError("Unexpected retry for " + event_id)
                pending.remove(event_id)
        if pending:
            sleep(1)
    if pending:
        raise RuntimeError(f"{len(pending)} assignments still incomplete. Check email preferences and logs.")
    print(f"{count} inbox items and {count} SMTP acceptances verified by ID after {monotonic() - start:.2f}s")


    # Mailpit can expire older messages. Check unique task subjects separately
    # from SMTP acknowledgements so a short retention window cannot mask gaps.
    subjects = Counter()
    offset = 0
    while True:
        with urlopen(f"http://127.0.0.1:8025/api/v1/messages?start={offset}&limit=100", timeout=10) as r:
            page = json.load(r)
        subjects.update(m["Subject"] for m in page["messages"])
        offset += len(page["messages"])
        if not page["messages"] or offset >= page["total"]:
            break
    matches = [subjects["Task assigned: " + e["taskId"]] for e in events]
    missing = matches.count(0)
    duplicates = sum(n > 1 for n in matches)
    print(f"Mailpit: {count - missing} matched tasks, {missing} missing, {duplicates} duplicated")
    if missing or duplicates:
        raise RuntimeError("Check Mailpit retention and the delivery attempts for this run")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--count", type=int, default=100)
    parser.add_argument("--rate", type=int, default=20)
    args = parser.parse_args()
    if not 1 <= args.count <= 2000 or not 1 <= args.rate <= 100:
        parser.error("Use 1–2000 events at 1–100 requests/second")
    run(args.count, args.rate)
