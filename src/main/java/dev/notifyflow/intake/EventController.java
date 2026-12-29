package dev.notifyflow.intake;

import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.util.Map;
import java.util.UUID;

import static org.springframework.http.HttpStatus.NOT_FOUND;

@RestController
@RequestMapping("/v1/events")
class EventController {
    private final ProducerQuota quota;
    private final io.micrometer.core.instrument.MeterRegistry metrics;
    private final EventStore store;
    private final JdbcTemplate db;

    EventController(EventStore store, JdbcTemplate db, ProducerQuota quota,
                    io.micrometer.core.instrument.MeterRegistry metrics) {
        this.quota = quota;
        this.metrics = metrics;
        this.store = store;
        this.db = db;
    }

    @PostMapping
    ResponseEntity<?> submit(@Valid @RequestBody Assignment event, Authentication caller) {
        if (!quota.allow(caller.getName())) {
            return ResponseEntity.status(429).header("Retry-After", "1")
                    .body(Map.of("error", "Quota exceeded", "retryAfterSeconds", 1));
        }
        var location = URI.create("/v1/events/" + event.eventId());
        boolean created = store.accept(event, caller.getName());
        metrics.counter("notifyflow.intake", "result", created ? "accepted" : "replayed").increment();
        return created
                ? ResponseEntity.accepted().location(location)
                    .body(Map.of("eventId", event.eventId(), "state", "ACCEPTED"))
                : ResponseEntity.ok().location(location).body(status(event.eventId(), caller));
    }

    @GetMapping("/{id}")
    @Transactional(readOnly = true)
    public Map<String, Object> status(@PathVariable UUID id, Authentication caller) {
        boolean operator = caller.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals("ROLE_OPERATOR"));
        var results = db.queryForList("""
                SELECT e.event_id AS "eventId", e.type, e.deliver_at AS "deliverAt", e.accepted_at AS "acceptedAt",
                       CASE WHEN o.published_at IS NULL AND e.deliver_at > now() THEN 'SCHEDULED'
                            WHEN o.published_at IS NULL THEN 'QUEUED' ELSE 'PUBLISHED' END AS publication,
                       o.attempts AS "publishAttempts",
                       CASE WHEN i.id IS NULL THEN 'PENDING_PROCESSING' ELSE 'AVAILABLE' END AS inbox,
                       COALESCE(j.state,'PENDING_PROCESSING') AS email, j.id AS "jobId",
                       j.next_try_at AS "nextTryAt", j.last_error_code AS "lastError"
                FROM events e JOIN outbox o USING (event_id)
                LEFT JOIN inbox i USING (event_id) LEFT JOIN email_jobs j USING (event_id)
                WHERE e.event_id=? AND (e.source_id=? OR ?)
                """, id, caller.getName(), operator);
        if (results.isEmpty()) throw new ResponseStatusException(NOT_FOUND, "Unknown event");
        var row = results.getFirst();
        row.put("attempts", db.queryForList("""
                SELECT started_at AS "startedAt", finished_at AS "finishedAt", outcome, error_code AS error
                FROM email_attempts WHERE job_id=? ORDER BY started_at
                """, row.get("jobId")));
        return row;
    }
}
