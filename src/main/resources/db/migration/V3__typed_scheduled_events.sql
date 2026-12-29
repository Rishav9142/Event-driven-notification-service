ALTER TABLE events DROP CONSTRAINT events_type_check;
ALTER TABLE events ADD CONSTRAINT events_type_check
    CHECK (type IN ('TASK_ASSIGNED','COMMENT_MENTIONED','TASK_DUE'));
ALTER TABLE events ADD COLUMN deliver_at timestamptz;
