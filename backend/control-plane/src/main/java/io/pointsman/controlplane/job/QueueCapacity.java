package io.pointsman.controlplane.job;

import io.pointsman.controlplane.web.ApiException;
import java.sql.Types;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Refuses jobs for full queues. Counting a long backlog for every submission would make submissions slower the more
 * jobs are waiting. One count therefore admits up to a tenth of the room it found, so that the check becomes exact as
 * the queue fills up. Each API instance can overshoot by that tenth: this protects the platform, it is no strict quota.
 */
@Component
class QueueCapacity {

    private static final long VALID_NANOS = Duration.ofSeconds(5).toNanos();

    private record Key(UUID organizationId, UUID queueId) {
    }

    private record Allowance(AtomicInteger left, long countedAt) {
        boolean take() {
            return System.nanoTime() - countedAt < VALID_NANOS && left.getAndDecrement() > 0;
        }
    }

    private final JdbcClient jdbc;
    private final Map<Key, Allowance> allowances = new ConcurrentHashMap<>();

    QueueCapacity(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** @param queueId null for the organization's default queue */
    void require(UUID organizationId, UUID queueId) {
        Key key = new Key(organizationId, queueId);
        Allowance allowance = allowances.get(key);
        if (allowance != null && allowance.take()) {
            return;
        }
        int room = countRoom(organizationId, queueId);
        if (room <= 0) {
            allowances.remove(key);
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "The queue is full. Try again once jobs have been processed.");
        }
        if (room / 10 > 0) {
            allowances.put(key, new Allowance(new AtomicInteger(room / 10), System.nanoTime()));
        } else {
            allowances.remove(key);
        }
    }

    private int countRoom(UUID organizationId, UUID queueId) {
        return jdbc.sql("""
                SELECT q.max_depth - (SELECT count(*) FROM (SELECT 1 FROM jobs j WHERE j.queue_id = q.id AND j.kind = 'TASK'
                                                              AND j.status IN ('PENDING', 'RETRYING') LIMIT q.max_depth) waiting)
                FROM queues q WHERE q.organization_id = :org AND CASE WHEN CAST(:queue AS uuid) IS NULL THEN q.name = 'default' ELSE q.id = :queue END""")
                .param("org", organizationId).param("queue", queueId, Types.OTHER).query(Integer.class).optional()
                .orElseThrow(() -> ApiException.invalid("Unknown queue"));
    }
}
