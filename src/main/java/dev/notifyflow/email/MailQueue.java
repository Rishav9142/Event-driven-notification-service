package dev.notifyflow.email;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.UUID;

@Service
class MailQueue {
    private final JdbcTemplate db;

    MailQueue(JdbcTemplate db) {
        this.db = db;
    }

    record Job(UUID id, UUID token, UUID eventId, int attempt, String address, String taskId, String title, String type) {}

    @Transactional
    public Optional<Job> claim() {
        var jobs = db.query("""
                WITH due AS (
                    SELECT id FROM email_jobs
                    WHERE state IN ('PENDING','RETRY_WAIT') AND next_try_at <= now()
                    ORDER BY next_try_at, id LIMIT 1 FOR UPDATE SKIP LOCKED
                )
                UPDATE email_jobs j SET state='SENDING', updated_at=now(), next_try_at=NULL,
                    attempts_in_cycle=attempts_in_cycle+1, claim_token=gen_random_uuid(),
                    lease_until=now()+interval '90 seconds'
                FROM due, events e JOIN users u ON u.id=e.recipient_id
                WHERE j.id=due.id AND j.event_id=e.event_id
                RETURNING j.id, j.claim_token, j.event_id, j.attempts_in_cycle, u.email, e.task_id, e.task_title, e.type
                """, (r, i) -> new Job(r.getObject(1, UUID.class), r.getObject(2, UUID.class),
                r.getObject(3, UUID.class), r.getInt(4), r.getString(5), r.getString(6), r.getString(7), r.getString(8)));
        jobs.stream().findFirst().ifPresent(job ->
                db.update("INSERT INTO email_attempts(id,job_id) VALUES (?,?)", job.token(), job.id()));
        return jobs.stream().findFirst();
    }

    @Transactional
    public boolean finish(Job job, DeliveryPolicy result) {
        int changed = db.update("""
                UPDATE email_jobs SET state=?, last_error_code=?, updated_at=now(),
                    next_try_at=now()+CAST(? AS integer)*interval '1 second', claim_token=NULL, lease_until=NULL
                WHERE id=? AND claim_token=? AND state='SENDING'
                """, result.state(), result.error(), result.delaySeconds(), job.id(), job.token());
        if (changed == 0) return false;
        db.update("""
                UPDATE email_attempts SET finished_at=now(), outcome=?, error_code=? WHERE id=?
                """, result.state(), result.error(), job.token());
        return true;
    }

    @Transactional
    public void expireLeases() {
        db.update("""
                WITH expired AS (
                    UPDATE email_jobs SET state='UNKNOWN', lease_until=NULL, claim_token=NULL,
                        last_error_code='LEASE_EXPIRED', updated_at=now()
                    WHERE state='SENDING' AND lease_until<now() RETURNING id
                )
                UPDATE email_attempts SET finished_at=now(), outcome='UNKNOWN', error_code='LEASE_EXPIRED'
                WHERE job_id IN (SELECT id FROM expired) AND finished_at IS NULL
                """);
    }

    @Transactional
    public boolean retry(UUID id, String operator, String reason) {
        int changed = db.update("""
                UPDATE email_jobs SET state='PENDING', next_try_at=now(), updated_at=now(),
                    attempts_in_cycle=0, last_error_code=NULL
                WHERE id=? AND state='FAILED'
                """, id);
        if (changed == 0) return false;
        db.update("INSERT INTO retry_audit(job_id,operator_id,reason) VALUES (?,?,?)", id, operator, reason);
        return true;
    }
}
