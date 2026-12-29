package dev.notifyflow.config;

import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class QueueMetrics {
    private final JdbcTemplate db;
    private final AtomicLong due;
    private final AtomicLong scheduled;
    private final AtomicLong waiting;
    private final AtomicLong review;

    QueueMetrics(JdbcTemplate db, MeterRegistry registry) {
        this.db = db;
        due = registry.gauge("notifyflow.outbox.due", new AtomicLong());
        scheduled = registry.gauge("notifyflow.outbox.scheduled", new AtomicLong());
        waiting = registry.gauge("notifyflow.email.waiting", new AtomicLong());
        review = registry.gauge("notifyflow.email.review", new AtomicLong());
    }

    @Scheduled(fixedDelay = 5000)
    void refresh() {
        db.query("""
                SELECT count(*) FILTER (WHERE e.deliver_at IS NULL OR e.deliver_at<=now()),
                       count(*) FILTER (WHERE e.deliver_at>now())
                FROM outbox o JOIN events e USING(event_id) WHERE published_at IS NULL
                """, rs -> { due.set(rs.getLong(1)); scheduled.set(rs.getLong(2)); });
        db.query("""
                SELECT count(*) FILTER (WHERE state IN ('PENDING','RETRY_WAIT','SENDING')),
                       count(*) FILTER (WHERE state IN ('UNKNOWN','FAILED')) FROM email_jobs
                """, rs -> { waiting.set(rs.getLong(1)); review.set(rs.getLong(2)); });
    }
}
