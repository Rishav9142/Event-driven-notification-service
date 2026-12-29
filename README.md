# NotifyFlow

**A Java notification service that keeps the inbox working during mail outages.** A task application submits an assignment, a comment mention or a reminder. NotifyFlow stores it in PostgreSQL, publishes it through Kafka at the requested time and tracks email and in-app delivery independently.

Java 21 · Spring Boot 4.2 · Kafka · PostgreSQL · Redis · WebSockets · Prometheus · Grafana

In a local run of 1,000 events at 20 requests per second, the test verified 1,000 inbox entries and 1,000 matching messages in Mailpit. See [test conditions and results](docs/verification.md) and the [benchmark driver](scripts/benchmark.py).

## Run locally

Start Docker Desktop or a Docker Engine with Compose v2. Use Python 3.10 or newer. Open a terminal in the directory containing compose.yaml. On Windows, use `py` if needed. On macOS/Linux, use `python3` if needed.

```sh
python scripts/setup.py
docker compose up -d --build
python scripts/demo.py
```

The first build downloads dependencies, runs unit tests and creates the application image. The demo waits for the API, posts a task and prints the event ID and delivery history. First-time startup can take a few minutes. Check `docker compose ps` and `docker compose logs --tail=100 app` if a service fails to start.

| Local link | What to do |
|---|---|
| [Delivery console](http://127.0.0.1:8080) | Select **Connect**. Paste the values of PRODUCER_TOKEN and RECIPIENT_TOKEN from .env into their respective fields. |
| [Mailpit](http://127.0.0.1:8025) | Check the email with the matching task ID. Messages stay local. |
| [Grafana](http://127.0.0.1:3000/d/notifyflow) | Sign in as admin using GRAFANA_PASSWORD from .env. The eight panels cover requests, queues, active sockets and delivery outcomes. |
| [Prometheus targets](http://127.0.0.1:9090/targets) | Confirm the notifyflow scrape is UP. |
| [API health](http://127.0.0.1:8080/actuator/health) | Check readiness. Mail downtime is deliberately excluded from health. |

Keep .env and .secrets private. The setup script generates random local keys and a scrape credential. Re-running it preserves existing values. The demo binds host ports 8080, 8025, 1025, 3000, 9090, 9092, 5432 and 6379 to loopback.

**Upgrading from 0.1.0.** Stop the old stack with `docker compose down` in the previous project directory. Preserve its .env and named volumes. Copy .env into this release and run the three startup commands above. Flyway applies V3. Existing demo keys now obtain short-lived JWTs. Raw keys no longer authorize regular API requests. Keep the old release separate, and back up any data you need before migrating.

## Try a 90-second demo

1. In the console, select **Comment mention**, set **Send** to **In 10 seconds** and send. Watch the status move from scheduled to published. The recipient's inbox refreshes through a WebSocket.
2. Mark the item read. Choose **Replay event**. The same event ID returns its previous result without adding a second email or resetting the read flag.
3. Disable email alerts. Send a new reminder and observe SKIPPED for email and AVAILABLE for the inbox. Re-enable email.
4. Run `python scripts/failure_demo.py` while viewing Grafana. The script stops Mailpit, waits for a retry, and restores Mailpit. Open the captured email. The inbox remained usable throughout.

## Architecture

```mermaid
flowchart TD
    A["Task app or console"] --> B["JWT and Redis quota"]
    B --> C["Spring Boot API"]
    C --> D["PostgreSQL events and outbox"]
    D --> E["Scheduled relay"]
    E --> F["Kafka notification.requested.v1"]
    F --> G["inbox-v1"]
    F --> H["email-v1"]
    G --> I["Persistent inbox"]
    I --> J["Redis Pub/Sub"]
    J --> K["WebSocket clients"]
    H --> L["Email jobs and attempts"]
    L --> M["SMTP worker"]
    M --> N["Mailpit"]
```

**Accept.** A producer generates a UUID once per logical event. A Redis Lua script applies a one-second fixed window per producer, starting on the first attempt. The default is 50 validated submissions per second including retries. Exceeding it returns 429 with Retry-After. If Redis is unavailable, intake returns 503 before writing. Existing inbox data stays readable.

**Commit.** An event, a snapshot of the recipient's email preference and an outbox entry commit together. A new request returns 202. An equivalent replay returns 200. Reusing a UUID with changed data, including a changed schedule, returns 409. A past or omitted deliverAt makes the record eligible immediately. Future events wait in the outbox, using the database clock.

**Publish.** The relay claims due rows with a lease and SKIP LOCKED. It waits for Kafka acknowledgement before marking the row published. A crash in between may cause replay. The Kafka value contains a version, event ID, recipient ID and type. The topic has three partitions keyed by recipient. The two listener groups each process the record.

**Consume.** Each listener confirms the reference against the shared database and inserts one channel row with a unique event ID. Commit precedes offset acknowledgement. Bad references go to separate inbox and email dead-letter topics. The consumer retries if quarantine publication fails.

**Notify.** A successful new inbox insert triggers a Redis Pub/Sub signal containing identifiers. Each app instance forwards signals only to the matching recipient. The client fetches the authoritative inbox on connect and on live updates. Pub/Sub signals are best effort. Refresh or reconnect after a missed signal.

**Deliver.** A separate worker sends plain-text templates. Temporary failures retry after about 10, 60 and 300 seconds with jitter. Permanent rejection or exhaustion ends the cycle. Operators can requeue a FAILED job with an audited reason. If acceptance is ambiguous, the worker records UNKNOWN. Inspect the X-NotifyFlow-Event header and provider logs before deciding how to reconcile it. SMTP_ACCEPTED only confirms server acceptance.

## API

Import [the OpenAPI contract](docs/openapi.yaml) into your API client. Exchange the relevant client key using POST /v1/auth/token with header X-Client-Key. Pass the resulting accessToken as a bearer token for up to 15 minutes. The web console keeps tokens in memory. It deliberately combines producer and recipient identities for the local demo.

| Key | Role and permissions |
|---|---|
| PRODUCER_TOKEN | Simulated task source. Submit events and track its own events. |
| RECIPIENT_TOKEN | Alex, user-42. Read the personal inbox, connect and update preferences. |
| SECOND_TOKEN | Sam, user-43. Separate inbox and email disabled initially. |
| OPERATOR_TOKEN | Track any event and retry a failed job. |
| METRICS_KEY | Scrape /actuator/prometheus via X-Metrics-Key. Separate from API tokens. |

| Method and route | Purpose |
|---|---|
| POST /v1/events | Submit TASK_ASSIGNED, COMMENT_MENTIONED or TASK_DUE |
| GET /v1/events/{eventId} | Inspect publication, job ID, channel states and attempt history |
| GET /v1/me/inbox | List 20 alerts at a time using cursor and optional unread filter |
| PUT /v1/me/inbox/{id}/read | Mark one owned item read |
| GET or PUT /v1/me/preferences | Inspect or change emailEnabled |
| POST /v1/me/live-ticket | Request a one-use ticket for /ws/inbox?ticket=... that expires after 20 seconds |
| POST /v1/admin/email/{jobId}/retry | Requeue a failed email with a reason |

Example notification body

```json
{
  "eventId": "bc973bb0-88cb-4a3a-b648-6a21d107cbf8",
  "type": "COMMENT_MENTIONED",
  "recipientId": "user-42",
  "taskId": "T-104",
  "taskTitle": "Review the checkout API",
  "occurredAt": "2026-12-20T15:30:00Z"
}
```

Use an ISO 8601 instant in the optional deliverAt field. Use the Location header to follow an accepted request.

## Develop and test

Open pom.xml in IntelliJ and choose JDK 21. The Maven wrapper downloads Maven 3.9.11. Use `.\mvnw.cmd` on Windows in place of `./mvnw`.

```sh
./mvnw clean verify
./mvnw -Pintegration verify
```

The second command requires Docker. Testcontainers launches ephemeral PostgreSQL, Kafka, Redis and Mailpit instances, starts Spring on a random port and checks schedule timing, WebSocket isolation, one-time tickets, delivery and replay. The regular unit build needs no Docker. GitHub Actions is configured to run both the integration profile and Compose-based scripts.

To debug the Java app in an IDE, stop the Compose app, then run `docker compose up -d postgres kafka redis mailpit`. Load the generated .env values into the IDE environment and launch dev.notifyflow.NotifyFlowApplication. The monitoring stack targets the Compose app by service name.

Run these checks against a disposable local demo with email enabled. The outage scripts stop or pause only their named Compose services, then restore them.

```sh
python scripts/smoke.py
python scripts/phase2.py
python scripts/failure_demo.py
python scripts/kafka_demo.py
python scripts/redis_demo.py
python scripts/benchmark.py --count 1000 --rate 20
```

Run the quota test with the default 50/s limit and no competing traffic. Leave a second between bursts. If an outage demo is interrupted, use `docker compose start mailpit` or `docker compose unpause kafka redis` as applicable. Use `docker compose down` to stop. Named volumes retain the database and broker. The captured mail and dashboard history are disposable.

## Boundaries

This is a portfolio service for localhost. The broker is single-node, Redis is local and the token issuer uses generated credentials for fixed demo identities. Before public deployment, use an identity provider, TLS, network isolation, broker and Redis access controls, input size limits, retention rules and an operations process for uncertain mail. The source application must also ensure every business event reaches this service. A source-side outbox is one way to do that.

See [the project summary and interview walkthrough](docs/resume.md) for the evidence behind the résumé bullets.
