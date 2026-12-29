package dev.notifyflow.intake;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.sql.Timestamp;
import java.util.Optional;
import java.util.UUID;

import static org.springframework.http.HttpStatus.*;

@Service
public class EventStore {
    private final JdbcTemplate db;

    public EventStore(JdbcTemplate db) {
        this.db = db;
    }

    public record Saved(Assignment event, String source, boolean emailEnabled) {}

    @Transactional
    public boolean accept(Assignment event, String source) {
        int rows = db.update("""
                INSERT INTO events(event_id,source_id,recipient_id,type,task_id,task_title,
                                   occurred_at,email_enabled_snapshot,deliver_at)
                SELECT ?,?,id,?,?,?,?,email_enabled,? FROM users WHERE id=?
                ON CONFLICT (event_id) DO NOTHING
                """, event.eventId(), source, event.type(), event.taskId(), event.taskTitle(),
                Timestamp.from(event.occurredAt()), event.deliverAt() == null ? null : Timestamp.from(event.deliverAt()),
                event.recipientId());
        if (rows == 1) {
            db.update("""
                    INSERT INTO outbox(event_id,next_try_at)
                    SELECT event_id,greatest(now(),deliver_at) FROM events WHERE event_id=?
                    """, event.eventId());
            return true;
        }
        var previous = find(event.eventId()).orElseThrow(
                () -> new ResponseStatusException(BAD_REQUEST, "Unknown recipient"));
        if (!previous.source().equals(source) || !previous.event().equals(event)) {
            throw new ResponseStatusException(CONFLICT, "Event ID already in use with different data");
        }
        return false;
    }

    public Optional<Saved> find(UUID id) {
        return db.query("SELECT * FROM events WHERE event_id=?", (rs, row) ->
                new Saved(new Assignment(id, rs.getString("type"), rs.getString("recipient_id"),
                        rs.getString("task_id"), rs.getString("task_title"),
                        rs.getTimestamp("occurred_at").toInstant(),
                        Optional.ofNullable(rs.getTimestamp("deliver_at")).map(Timestamp::toInstant).orElse(null)),
                        rs.getString("source_id"), rs.getBoolean("email_enabled_snapshot")), id)
                .stream().findFirst();
    }
}
