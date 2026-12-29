CREATE TABLE users (
    id text PRIMARY KEY,
    email text NOT NULL UNIQUE,
    email_enabled boolean NOT NULL DEFAULT true
);

CREATE TABLE events (
    event_id uuid PRIMARY KEY,
    source_id text NOT NULL,
    recipient_id text NOT NULL REFERENCES users(id),
    type text NOT NULL CHECK (type = 'TASK_ASSIGNED'),
    task_id text NOT NULL,
    task_title text NOT NULL,
    occurred_at timestamptz NOT NULL,
    accepted_at timestamptz NOT NULL DEFAULT now(),
    email_enabled_snapshot boolean NOT NULL
);

CREATE TABLE outbox (
    event_id uuid PRIMARY KEY REFERENCES events,
    created_at timestamptz NOT NULL DEFAULT now(),
    published_at timestamptz,
    next_try_at timestamptz NOT NULL DEFAULT now(),
    attempts integer NOT NULL DEFAULT 0,
    lease_until timestamptz,
    claim_token uuid
);
CREATE INDEX pending_publish ON outbox(next_try_at, event_id) WHERE published_at IS NULL;

CREATE TABLE inbox (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    event_id uuid NOT NULL UNIQUE REFERENCES events,
    recipient_id text NOT NULL REFERENCES users,
    body text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    read_at timestamptz
);
CREATE INDEX inbox_page ON inbox(recipient_id, created_at DESC, id DESC);

CREATE TABLE email_jobs (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    event_id uuid NOT NULL UNIQUE REFERENCES events,
    state text NOT NULL CHECK (state IN
        ('SKIPPED','PENDING','SENDING','SMTP_ACCEPTED','RETRY_WAIT','FAILED','UNKNOWN')),
    next_try_at timestamptz,
    attempts_in_cycle int NOT NULL DEFAULT 0,
    lease_until timestamptz,
    claim_token uuid,
    last_error_code text,
    updated_at timestamptz NOT NULL DEFAULT now(),
    CHECK ((state IN ('PENDING','RETRY_WAIT')) = (next_try_at IS NOT NULL)),
    CHECK ((state = 'SENDING') = (lease_until IS NOT NULL AND claim_token IS NOT NULL))
);
CREATE INDEX due_mail ON email_jobs(next_try_at,id) WHERE state IN ('PENDING','RETRY_WAIT');
CREATE INDEX expired_mail ON email_jobs(lease_until) WHERE state = 'SENDING';

CREATE TABLE email_attempts (
    id uuid PRIMARY KEY,
    job_id uuid NOT NULL REFERENCES email_jobs,
    started_at timestamptz NOT NULL DEFAULT now(),
    finished_at timestamptz,
    outcome text NOT NULL DEFAULT 'SENDING',
    error_code text
);
CREATE INDEX attempt_history ON email_attempts(job_id, started_at);

CREATE TABLE retry_audit (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    job_id uuid NOT NULL REFERENCES email_jobs,
    operator_id text NOT NULL,
    reason text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now()
);
