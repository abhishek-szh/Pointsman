package io.pointsman.controlplane.dashboard;

import io.pointsman.common.support.Json;
import io.pointsman.controlplane.security.CurrentUser;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;

/** Figures for the overview page, all computed from the jobs table. */
@Service
class DashboardService {

    enum Window {
        HOUR(Duration.ofHours(1), Duration.ofMinutes(1)),
        DAY(Duration.ofDays(1), Duration.ofMinutes(30)),
        WEEK(Duration.ofDays(7), Duration.ofHours(6));

        final Duration length;
        final Duration bucket;

        Window(Duration length, Duration bucket) {
            this.length = length;
            this.bucket = bucket;
        }
    }

    record Point(Instant time, long succeeded, long failed) {
    }

    record Workers(long online, long draining, long capacity, long active) {
    }

    /**
     * {@code statusCounts}, {@code waiting} and {@code workers} describe the present. The other figures cover the window.
     *
     * @param successRate null while nothing has finished
     */
    record Overview(Map<String, Long> statusCounts, long total, long waiting, long succeeded, long failed, Double successRate,
                    Double avgExecutionSeconds, Double avgQueueSeconds, Workers workers, List<Point> throughput, Instant computedAt) {
    }

    record WorkerView(UUID id, String name, String status, List<String> taskTypes, int maxConcurrency, int activeCount, long completed,
                      Instant registeredAt, Instant lastHeartbeatAt) {
    }

    private static final Logger log = LoggerFactory.getLogger(DashboardService.class);
    /** Short enough to go unnoticed, long enough that many open dashboards cost one computation. */
    private static final Duration CACHE_TTL = Duration.ofSeconds(2);

    private final JdbcClient jdbc;
    private final StringRedisTemplate redis;
    private final Json json;

    DashboardService(JdbcClient jdbc, StringRedisTemplate redis, Json json) {
        this.jdbc = jdbc;
        this.redis = redis;
        this.json = json;
    }

    @PreAuthorize("hasRole('VIEWER')")
    Overview overview(CurrentUser user, Window window) {
        String key = "overview:" + user.organizationId() + ":" + window;
        try {
            String cached = redis.opsForValue().get(key);
            if (cached != null) {
                return json.read(cached, Overview.class);
            }
        } catch (DataAccessException e) {
            log.debug("Dashboard cache unavailable", e);
        }
        Overview overview = compute(user.organizationId(), window);
        try {
            redis.opsForValue().set(key, json.write(overview), CACHE_TTL);
        } catch (DataAccessException e) {
            log.debug("Dashboard cache unavailable", e);
        }
        return overview;
    }

    private Overview compute(UUID org, Window window) {
        Map<String, Long> counts = jdbc.sql("SELECT status, count(*) FROM jobs WHERE organization_id = ? GROUP BY status").param(org)
                .query((rs, n) -> Map.entry(rs.getString(1), rs.getLong(2))).list().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
        List<Point> throughput = jdbc.sql("""
                WITH buckets AS (
                    SELECT generate_series(date_bin(:bucket * interval '1 second', now() - :length * interval '1 second', 'epoch'), now(),
                                           :bucket * interval '1 second') AS time),
                finished AS (
                    SELECT date_bin(:bucket * interval '1 second', finished_at, 'epoch') AS time,
                           count(*) FILTER (WHERE status = 'SUCCEEDED') AS succeeded,
                           count(*) FILTER (WHERE status IN ('FAILED', 'TIMED_OUT', 'DEAD_LETTERED')) AS failed
                    FROM jobs WHERE organization_id = :org AND finished_at >= now() - (:length + :bucket) * interval '1 second' GROUP BY 1)
                SELECT b.time, COALESCE(f.succeeded, 0) AS succeeded, COALESCE(f.failed, 0) AS failed
                FROM buckets b LEFT JOIN finished f USING (time) ORDER BY b.time""")
                .param("bucket", window.bucket.toSeconds()).param("length", window.length.toSeconds()).param("org", org)
                .query(Point.class).list();
        long succeeded = throughput.stream().mapToLong(Point::succeeded).sum();
        long failed = throughput.stream().mapToLong(Point::failed).sum();
        record Averages(Double execution, Double queue) {
        }
        Averages averages = jdbc.sql("""
                SELECT avg(extract(epoch FROM finished_at - started_at))::double precision AS execution,
                       avg(extract(epoch FROM started_at - available_at)) FILTER (WHERE attempt = 1)::double precision AS queue
                FROM jobs WHERE organization_id = :org AND kind = 'TASK' AND status = 'SUCCEEDED'
                  AND finished_at >= now() - :length * interval '1 second'""")
                .param("org", org).param("length", window.length.toSeconds()).query(Averages.class).single();
        Workers workers = jdbc.sql("""
                SELECT count(*) FILTER (WHERE status = 'ONLINE') AS online, count(*) FILTER (WHERE status = 'DRAINING') AS draining,
                       COALESCE(sum(max_concurrency) FILTER (WHERE status = 'ONLINE'), 0) AS capacity,
                       COALESCE(sum(active_count) FILTER (WHERE status <> 'OFFLINE'), 0) AS active FROM workers""").query(Workers.class).single();
        return new Overview(counts, counts.values().stream().mapToLong(Long::longValue).sum(),
                counts.getOrDefault("PENDING", 0L) + counts.getOrDefault("RETRYING", 0L) + counts.getOrDefault("QUEUED", 0L),
                succeeded, failed, succeeded + failed == 0 ? null : (double) succeeded / (succeeded + failed),
                averages.execution(), averages.queue(), workers, throughput, Instant.now());
    }

    /** Workers are shared by all organizations, so everyone sees the same fleet but no foreign jobs. */
    @PreAuthorize("hasRole('VIEWER')")
    List<WorkerView> workers() {
        return jdbc.sql("""
                SELECT w.*, (SELECT count(*) FROM job_executions e WHERE e.worker_id = w.id AND e.status = 'SUCCEEDED') AS completed
                FROM workers w WHERE w.status <> 'OFFLINE' OR w.last_heartbeat_at > now() - interval '1 day'
                ORDER BY w.status = 'OFFLINE', w.name, w.registered_at DESC LIMIT 200""")
                .query((rs, n) -> new WorkerView(rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("status"),
                        List.of((String[]) rs.getArray("task_types").getArray()), rs.getInt("max_concurrency"), rs.getInt("active_count"),
                        rs.getLong("completed"), rs.getTimestamp("registered_at").toInstant(), rs.getTimestamp("last_heartbeat_at").toInstant()))
                .list();
    }

    /** Task types that at least one live worker can run. */
    @PreAuthorize("hasRole('VIEWER')")
    List<String> taskTypes() {
        return jdbc.sql("SELECT DISTINCT unnest(task_types) FROM workers WHERE status = 'ONLINE' ORDER BY 1").query(String.class).list();
    }
}
