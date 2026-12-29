package dev.notifyflow.messaging;

import dev.notifyflow.intake.EventStore;
import dev.notifyflow.live.InboxHub;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

@Component
class ChannelListeners {
    private final InboxHub hub;
    private final JdbcTemplate db;
    private final KafkaTemplate<String, byte[]> kafka;
    private final ObjectMapper mapper;
    private final EventStore store;
    private final MeterRegistry metrics;

    ChannelListeners(JdbcTemplate db, KafkaTemplate<String, byte[]> kafka,
                     ObjectMapper mapper, EventStore store, MeterRegistry metrics, InboxHub hub) {
        this.hub = hub;
        this.db = db;
        this.kafka = kafka;
        this.mapper = mapper;
        this.store = store;
        this.metrics = metrics;
    }

    @KafkaListener(topics = KafkaTopics.MAIN, groupId = "inbox-v1")
    void inbox(ConsumerRecord<String, byte[]> record) throws Exception {
        resolve(record, KafkaTopics.INBOX_DLT).ifPresent(saved -> {
            var event = saved.event();
            int inserted = db.update("""
                    INSERT INTO inbox(event_id,recipient_id,body) VALUES (?,?,?)
                    ON CONFLICT (event_id) DO NOTHING
                    """, event.eventId(), event.recipientId(), event.message());
            if (inserted == 1) hub.signal(event.recipientId(), event.eventId());
        });
    }

    @KafkaListener(topics = KafkaTopics.MAIN, groupId = "email-v1")
    void email(ConsumerRecord<String, byte[]> record) throws Exception {
        resolve(record, KafkaTopics.EMAIL_DLT).ifPresent(saved ->
                db.update("""
                        INSERT INTO email_jobs(event_id,state,next_try_at)
                        VALUES (?,?,CASE WHEN ? THEN now() ELSE NULL END)
                        ON CONFLICT (event_id) DO NOTHING
                        """, saved.event().eventId(), saved.emailEnabled() ? "PENDING" : "SKIPPED",
                        saved.emailEnabled()));
    }

    private Optional<EventStore.Saved> resolve(ConsumerRecord<String, byte[]> record, String dlt) throws Exception {
        EventReference ref = null;
        try {
            if (record.value() != null) ref = mapper.readValue(record.value(), EventReference.class);
        } catch (JacksonException malformed) {
            // Quarantine below. Do not log the raw payload.
        }
        if (ref != null && ref.validFor(record.key())) {
            var saved = store.find(ref.eventId());
            if (saved.isPresent() && ref.matches(saved.get().event())) return saved;
        }
        var bad = new ProducerRecord<>(dlt, record.partition(), record.key(), record.value());
        bad.headers().add("original-offset", Long.toString(record.offset()).getBytes(StandardCharsets.UTF_8));
        kafka.send(bad).get(12, TimeUnit.SECONDS);
        metrics.counter("notifyflow.quarantined", "topic", dlt).increment();
        return Optional.empty();
    }
}
