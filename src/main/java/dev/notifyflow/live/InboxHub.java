package dev.notifyflow.live;

import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.*;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.TextWebSocketHandler;

@Component
public class InboxHub extends TextWebSocketHandler {
    static final String CHANNEL = "notifyflow:inbox";
    private final StringRedisTemplate redis;
    private final MeterRegistry metrics;
    private final Map<String, WebSocketSession> clients = new ConcurrentHashMap<>();

    public InboxHub(StringRedisTemplate redis, MeterRegistry metrics) {
        this.redis = redis;
        this.metrics = metrics;
        metrics.gauge("notifyflow.live.sessions", clients, Map::size);
    }

    // Only publish identifiers after the inbox insert commits. REST is authoritative.
    public void signal(String recipient, UUID eventId) {
        try {
            redis.convertAndSend(CHANNEL, recipient + ":" + eventId);
        } catch (DataAccessException unavailable) {
            metrics.counter("notifyflow.live.missed").increment();
        }
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        clients.put(session.getId(), new ConcurrentWebSocketSessionDecorator(session, 3000, 16384));
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        clients.remove(session.getId());
    }

    void broadcast(String payload) {
        String[] fields = payload.split(":", 2);
        if (fields.length != 2) return;
        var message = new TextMessage("{\"eventId\":\"" + UUID.fromString(fields[1]) + "\"}");
        for (var client : clients.values()) {
            if (!fields[0].equals(client.getAttributes().get("recipient")) || expired(client)) continue;
            try {
                client.sendMessage(message);
                metrics.counter("notifyflow.live.sent").increment();
            } catch (IOException | RuntimeException disconnected) {
                close(client);
            }
        }
    }

    private boolean expired(WebSocketSession client) {
        return Instant.now().getEpochSecond() >= (long) client.getAttributes().get("expiry");
    }

    @Scheduled(fixedDelay = 5000)
    void expire() {
        clients.values().stream().filter(this::expired).forEach(this::close);
    }

    private void close(WebSocketSession client) {
        clients.remove(client.getId());
        try {
            client.close(CloseStatus.POLICY_VIOLATION);
        } catch (IOException alreadyClosed) {
            // Session has already been removed from the registry.
        }
    }
}
