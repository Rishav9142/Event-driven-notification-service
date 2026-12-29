package dev.notifyflow.intake;

import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
class ProducerQuota {
    // Start a one-second window on first use. No gap between increment and expiry.
    private static final DefaultRedisScript<Long> COUNTER = new DefaultRedisScript<>("""
            local n = redis.call('INCR', KEYS[1])
            if n == 1 then redis.call('PEXPIRE', KEYS[1], 1000) end
            return n
            """, Long.class);
    private final StringRedisTemplate redis;
    private final MeterRegistry metrics;
    private final int limit;

    ProducerQuota(StringRedisTemplate redis, MeterRegistry metrics,
                  @Value("${notifyflow.requests-per-second}") int limit) {
        this.redis = redis;
        this.metrics = metrics;
        if (limit < 1) throw new IllegalArgumentException("Rate limit must be positive");
        this.limit = limit;
    }

    boolean allow(String source) {
        try {
            Long n = redis.execute(COUNTER, List.of("notifyflow:quota:" + source));
            if (n != null && n <= limit) return true;
            metrics.counter("notifyflow.throttled").increment();
            return false;
        } catch (DataAccessException unavailable) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Rate limiter unavailable");
        }
    }
}
