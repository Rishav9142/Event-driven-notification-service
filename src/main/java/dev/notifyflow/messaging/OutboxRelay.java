package dev.notifyflow.messaging;

import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

@Component
class OutboxRelay {
    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
    private final JdbcTemplate db;
    private final KafkaTemplate<String, byte[]> kafka;
    private final ObjectMapper mapper;
    private final MeterRegistry metrics;

    OutboxRelay(JdbcTemplate db, KafkaTemplate<String, byte[]> kafka, ObjectMapper mapper, MeterRegistry metrics) {
        this.db = db;
        this.kafka = kafka;
        this.mapper = mapper;
        this.metrics = metrics;
    }

    @Scheduled(fixedDelay = 250)
    void publish() {
        // Each claim is a single committed statement. No connection is held while waiting on Kafka.
        for (int count = 0; count < 50; count++) {
            UUID token = UUID.randomUUID();
            var claimed = db.query("""
                    WITH due AS (
                        SELECT event_id FROM outbox
                        WHERE published_at IS NULL AND next_try_at <= now()
                          AND (lease_until IS NULL OR lease_until < now())
                        ORDER BY next_try_at, event_id LIMIT 1 FOR UPDATE SKIP LOCKED
                    )
                    UPDATE outbox o SET attempts=attempts+1, claim_token=?, lease_until=now()+interval '30 seconds'
                    FROM due JOIN events e USING(event_id) WHERE o.event_id=due.event_id
                    RETURNING e.event_id, e.recipient_id, e.type
                    """, (rs, i) -> new EventReference(1, rs.getObject(1, UUID.class),
                    rs.getString(2), rs.getString(3)), token);
            if (claimed.isEmpty()) return;
            var event = claimed.getFirst();
            try {
                kafka.send(KafkaTopics.MAIN, event.recipientId(), mapper.writeValueAsBytes(event))
                        .get(12, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception e) {
                log.warn("Publish delayed eventId={} cause={}", event.eventId(), e.getClass().getSimpleName());
                db.update("""
                        UPDATE outbox SET claim_token=NULL, lease_until=NULL,
                            next_try_at=now()+ (power(2,least(attempts,6)) + ?) * interval '1 second'
                        WHERE event_id=? AND claim_token=?
                        """, ThreadLocalRandom.current().nextDouble(), event.eventId(), token);
                metrics.counter("notifyflow.publish", "result", "retry").increment();
                return;
            }
            db.update("""
                    UPDATE outbox SET published_at=now(), claim_token=NULL, lease_until=NULL
                    WHERE event_id=? AND claim_token=?
                    """, event.eventId(), token);
            metrics.counter("notifyflow.publish", "result", "acknowledged").increment();
        }
    }
}
