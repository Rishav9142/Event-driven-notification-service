package dev.notifyflow.inbox;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.security.Principal;
import java.util.List;
import java.util.UUID;
import java.time.Instant;
import java.sql.Timestamp;

import static org.springframework.http.HttpStatus.*;

@RestController
@RequestMapping("/v1/me")
class InboxController {
    private final JdbcTemplate db;

    InboxController(JdbcTemplate db) {
        this.db = db;
    }

    record Item(UUID id, UUID eventId, String body, Instant createdAt, Instant readAt) {}
    record Page(List<Item> items, UUID nextCursor) {}
    record Preferences(@NotNull Boolean emailEnabled) {}

    @GetMapping("/inbox")
    Page inbox(Principal who, @RequestParam(defaultValue = "false") boolean unread,
               @RequestParam(required = false) UUID cursor) {
        List<Item> items = db.query("""
                SELECT id,event_id,body,created_at,read_at FROM inbox
                WHERE recipient_id=? AND (NOT ? OR read_at IS NULL)
                AND (CAST(? AS uuid) IS NULL OR (created_at,id) <
                    (SELECT created_at,id FROM inbox WHERE id=? AND recipient_id=?))
                ORDER BY created_at DESC, id DESC LIMIT 21
                """, (rs, index) -> {
            Timestamp read = rs.getTimestamp("read_at");
            return new Item(rs.getObject("id", UUID.class), rs.getObject("event_id", UUID.class),
                    rs.getString("body"), rs.getTimestamp("created_at").toInstant(),
                    read == null ? null : read.toInstant());
        }, who.getName(), unread, cursor, cursor, who.getName());
        return items.size() <= 20 ? new Page(items, null) : new Page(items.subList(0, 20), items.get(19).id());
    }

    @PutMapping("/inbox/{id}/read")
    @ResponseStatus(NO_CONTENT)
    void read(@PathVariable UUID id, Principal who) {
        if (db.update("UPDATE inbox SET read_at=coalesce(read_at,now()) WHERE id=? AND recipient_id=?",
                id, who.getName()) == 0) throw new ResponseStatusException(NOT_FOUND, "Unknown inbox item");
    }

    @GetMapping("/preferences")
    Preferences preferences(Principal who) {
        return new Preferences(db.queryForObject(
                "SELECT email_enabled FROM users WHERE id=?", Boolean.class, who.getName()));
    }

    @PutMapping("/preferences")
    Preferences update(@Valid @RequestBody Preferences preferences, Principal who) {
        db.update("UPDATE users SET email_enabled=? WHERE id=?", preferences.emailEnabled(), who.getName());
        return preferences;
    }
}
