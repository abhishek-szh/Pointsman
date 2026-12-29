package io.pointsman.controlplane.security;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

/** Fixed one-minute windows in Redis, shared by all instances. Lets requests through while Redis is unavailable. */
@Component
public class RateLimiter {

    private static final Logger log = LoggerFactory.getLogger(RateLimiter.class);
    private static final RedisScript<Long> COUNT = RedisScript.of("""
            local n = redis.call('INCR', KEYS[1])
            if n == 1 then redis.call('EXPIRE', KEYS[1], 60) end
            return n""", Long.class);

    private final StringRedisTemplate redis;
    private final Counter unavailable;

    RateLimiter(StringRedisTemplate redis, MeterRegistry meters) {
        this.redis = redis;
        this.unavailable = meters.counter("pointsman.ratelimit.unavailable");
    }

    public boolean allow(String bucket, int perMinute) {
        try {
            Long count = redis.execute(COUNT, List.of("rate:" + bucket));
            return count == null || count <= perMinute;
        } catch (DataAccessException e) {
            unavailable.increment();
            log.debug("Rate limiter unavailable, allowing the request", e);
            return true;
        }
    }
}
