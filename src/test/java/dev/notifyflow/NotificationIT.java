package dev.notifyflow;

import java.net.URI;
import java.net.http.*;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.lifecycle.Startables;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.*;

/** Run with -Pintegration. Setting -DexternalDemo=true reuses a local demo on loopback. */
class NotificationIT {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(java.time.Duration.ofSeconds(5)).build();
    private String base;

    @Test
    void schedulesAndDeliversToTheCorrectRecipient() throws Exception {
        if (Boolean.getBoolean("externalDemo")) {
            base = "http://127.0.0.1:8080";
            exercise(System.getenv("PRODUCER_TOKEN"), System.getenv("RECIPIENT_TOKEN"), System.getenv("SECOND_TOKEN"));
            return;
        }
        var password = UUID.randomUUID().toString();
        try (var pg = new GenericContainer<>("postgres:17-alpine")
                     .withEnv("POSTGRES_USER", "notifyflow").withEnv("POSTGRES_PASSWORD", password).withExposedPorts(5432);
             var kafka = new KafkaContainer("apache/kafka:4.4.0");
             var redis = new GenericContainer<>("redis:7.4.5-alpine").withExposedPorts(6379);
             var mail = new GenericContainer<>("axllent/mailpit:v1.27.4").withExposedPorts(1025)) {
            Startables.deepStart(pg, kafka, redis, mail).join();
            String producer = key(), recipient = key(), second = key();
            try (var app = SpringApplication.run(NotifyFlowApplication.class,
                    "--server.port=0", "--server.address=127.0.0.1",
                    "--spring.datasource.url=jdbc:postgresql://" + pg.getHost() + ":" + pg.getMappedPort(5432) + "/notifyflow",
                    "--spring.datasource.password=" + password,
                    "--spring.kafka.bootstrap-servers=" + kafka.getBootstrapServers(),
                    "--spring.data.redis.host=" + redis.getHost(), "--spring.data.redis.port=" + redis.getMappedPort(6379),
                    "--spring.mail.host=" + mail.getHost(), "--spring.mail.port=" + mail.getMappedPort(1025),
                    "--notifyflow.producer-token=" + producer, "--notifyflow.recipient-token=" + recipient,
                    "--notifyflow.second-token=" + second, "--notifyflow.operator-token=" + key(),
                    "--notifyflow.jwt-secret=" + key(), "--notifyflow.metrics-key=" + key())) {
                base = "http://127.0.0.1:" + app.getEnvironment().getRequiredProperty("local.server.port");
                exercise(producer, recipient, second);
            }
        }
    }

    private String key() {
        return (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", "");
    }

    private String jwt(String key) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(base + "/v1/auth/token"))
                .header("X-Client-Key", key).POST(HttpRequest.BodyPublishers.noBody()).build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        return JSON.readTree(response.body()).get("accessToken").asString();
    }

    private String api(String path, String token, String body, int expected) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(base + path))
                .timeout(java.time.Duration.ofSeconds(10))
                .header("Authorization", "Bearer " + token).header("Content-Type", "application/json");
        if (body != null) request.POST(HttpRequest.BodyPublishers.ofString(body));
        var response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(path).isEqualTo(expected);
        return response.body();
    }

    private URI ticket(String recipient) throws Exception {
        String data = api("/v1/me/live-ticket", recipient, "", 200);
        return URI.create(base.replace("http:", "ws:") + "/ws/inbox?ticket=" + JSON.readTree(data).get("ticket").asString());
    }

    private static class Stream implements WebSocket.Listener {
        final BlockingQueue<String> events = new LinkedBlockingQueue<>();

        @Override
        public CompletionStage<?> onText(WebSocket session, CharSequence message, boolean last) {
            events.add(message.toString());
            session.request(1);
            return null;
        }
    }

    private void exercise(String producerKey, String recipientKey, String secondKey) throws Exception {
        String producer = jwt(producerKey);
        var first = new Stream();
        var other = new Stream();
        var link = ticket(jwt(recipientKey));
        var a = http.newWebSocketBuilder().buildAsync(link, first).get(5, TimeUnit.SECONDS);
        var b = http.newWebSocketBuilder().buildAsync(ticket(jwt(secondKey)), other).get(5, TimeUnit.SECONDS);
        try {
            assertThatThrownBy(() -> http.newWebSocketBuilder().buildAsync(link, new Stream()).join())
                    .hasCauseInstanceOf(WebSocketHandshakeException.class);
            UUID id = UUID.randomUUID();
            String path = "/v1/events/" + id;
            Instant due = Instant.now().plusSeconds(3);
            String payload = """
                    {"eventId":"%s","type":"TASK_DUE","recipientId":"user-42","taskId":"T-29",
                     "taskTitle":"Review release notes","occurredAt":"%s","deliverAt":"%s"}
                    """.formatted(id, Instant.now(), due);
            api("/v1/events", producer, payload, 202);
            assertThat(api(path, producer, null, 200)).contains("SCHEDULED");
            String signal = first.events.poll(45, TimeUnit.SECONDS);
            assertThat(signal).contains(id.toString());
            assertThat(Instant.now()).isAfterOrEqualTo(due);
            api("/v1/events", producer, payload, 200);
            assertThat(other.events.poll(500, TimeUnit.MILLISECONDS)).isNull();
            assertThat(first.events.poll(500, TimeUnit.MILLISECONDS)).isNull();
            org.awaitility.Awaitility.await().atMost(20, TimeUnit.SECONDS).untilAsserted(() -> {
                var status = api(path, producer, null, 200);
                assertThat(status).contains("AVAILABLE", "SMTP_ACCEPTED");
            });
        } finally {
            a.abort();
            b.abort();
        }
    }
}
