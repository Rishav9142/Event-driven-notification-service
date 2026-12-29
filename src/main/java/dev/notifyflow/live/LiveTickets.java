package dev.notifyflow.live;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.*;
import org.springframework.http.server.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;
import org.springframework.web.util.UriComponentsBuilder;

@RestController
class LiveTickets implements HandshakeInterceptor {
    private static final String PREFIX = "notifyflow:ticket:";
    private final StringRedisTemplate redis;

    LiveTickets(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @PostMapping("/v1/me/live-ticket")
    ResponseEntity<?> issue(@AuthenticationPrincipal Jwt jwt) {
        String ticket = UUID.randomUUID().toString();
        redis.opsForValue().set(PREFIX + ticket, jwt.getSubject() + ":" + jwt.getExpiresAt().getEpochSecond(),
                Duration.ofSeconds(20));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of("ticket", ticket));
    }

    @Override
    public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
            WebSocketHandler handler, Map<String, Object> attributes) {
        String ticket = UriComponentsBuilder.fromUri(request.getURI()).build().getQueryParams().getFirst("ticket");
        if (ticket != null && ticket.matches("[0-9a-f-]{36}")) {
            String value = redis.opsForValue().getAndDelete(PREFIX + ticket);
            if (value != null) {
                String[] parts = value.split(":", 2);
                long expiry = Long.parseLong(parts[1]);
                if (expiry > Instant.now().getEpochSecond()) {
                    attributes.put("recipient", parts[0]);
                    attributes.put("expiry", expiry);
                    return true;
                }
            }
        }
        response.setStatusCode(HttpStatus.UNAUTHORIZED);
        return false;
    }

    @Override
    public void afterHandshake(ServerHttpRequest req, ServerHttpResponse res, WebSocketHandler h, Exception ex) {}
}
