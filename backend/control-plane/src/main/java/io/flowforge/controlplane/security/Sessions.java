package io.flowforge.controlplane.security;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Answers "may this session still be used?" on every request, which is what makes logout effective before the access
 * token expires. PostgreSQL decides; Redis remembers the answer for a minute. An emptied Redis therefore only costs
 * lookups and never revives a revoked session.
 */
@Component
public class Sessions {

    private static final Logger log = LoggerFactory.getLogger(Sessions.class);
    private static final Duration CACHE_TTL = Duration.ofSeconds(60);
    private static final String ACTIVE = "1";
    private static final String REVOKED = "0";

    private final JdbcClient jdbc;
    private final StringRedisTemplate redis;

    Sessions(JdbcClient jdbc, StringRedisTemplate redis) {
        this.jdbc = jdbc;
        this.redis = redis;
    }

    public boolean isActive(UUID sessionId) {
        try {
            String cached = redis.opsForValue().get(key(sessionId));
            if (cached != null) {
                return cached.equals(ACTIVE);
            }
        } catch (DataAccessException e) {
            log.debug("Session cache unavailable, asking the database", e);
        }
        boolean active = jdbc.sql("SELECT EXISTS (SELECT 1 FROM refresh_tokens WHERE family_id = ? AND revoked_at IS NULL AND expires_at > now())")
                .param(sessionId).query(Boolean.class).single();
        try {
            // Only if absent: must not overwrite a revocation that happened since the lookup.
            redis.opsForValue().setIfAbsent(key(sessionId), active ? ACTIVE : REVOKED, CACHE_TTL);
        } catch (DataAccessException e) {
            log.debug("Session cache unavailable", e);
        }
        return active;
    }

    @Transactional
    public void revoke(UUID sessionId) {
        jdbc.sql("UPDATE refresh_tokens SET revoked_at = now() WHERE family_id = ? AND revoked_at IS NULL").param(sessionId).update();
        forget(List.of(sessionId));
    }

    /** Ends all sessions of a user in one organization, so role changes take effect immediately. */
    @Transactional
    public void revokeAll(UUID userId, UUID organizationId) {
        forget(jdbc.sql("""
                UPDATE refresh_tokens SET revoked_at = now()
                WHERE user_id = ? AND organization_id = ? AND revoked_at IS NULL RETURNING family_id""")
                .params(userId, organizationId).query(UUID.class).list());
    }

    /** Ends all sessions of a user everywhere. */
    @Transactional
    public void revokeAll(UUID userId) {
        forget(jdbc.sql("UPDATE refresh_tokens SET revoked_at = now() WHERE user_id = ? AND revoked_at IS NULL RETURNING family_id")
                .param(userId).query(UUID.class).list());
    }

    private void forget(List<UUID> sessionIds) {
        try {
            sessionIds.stream().distinct().forEach(id -> redis.opsForValue().set(key(id), REVOKED, CACHE_TTL));
        } catch (DataAccessException e) {
            log.warn("Could not update the session cache; revocation takes effect within {}s", CACHE_TTL.toSeconds(), e);
        }
    }

    private static String key(UUID sessionId) {
        return "session:" + sessionId;
    }
}
