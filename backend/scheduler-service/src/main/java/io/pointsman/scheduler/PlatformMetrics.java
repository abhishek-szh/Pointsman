package io.pointsman.scheduler;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Platform-wide gauges sampled from the database. Every scheduler instance reports the same values, so dashboards
 * aggregate them with max(), not sum().
 */
@Component
class PlatformMetrics {

    private static final List<String> ACTIVE = List.of("PENDING", "QUEUED", "RUNNING", "RETRYING", "DEAD_LETTERED");

    private final JdbcClient jdbc;
    private final Map<String, Double> values = new ConcurrentHashMap<>();

    PlatformMetrics(JdbcClient jdbc, MeterRegistry meters) {
        this.jdbc = jdbc;
        ACTIVE.forEach(status -> Gauge.builder("pointsman.jobs", () -> value("jobs." + status)).tag("status", status).register(meters));
        Gauge.builder("pointsman.jobs.oldest.waiting.seconds", () -> value("oldest")).register(meters);
        Gauge.builder("pointsman.outbox.size", () -> value("outbox")).register(meters);
        Gauge.builder("pointsman.workers.online", () -> value("workers")).register(meters);
        Gauge.builder("pointsman.workers.capacity", () -> value("capacity")).register(meters);
        Gauge.builder("pointsman.workers.active", () -> value("active")).register(meters);
    }

    private double value(String key) {
        return values.getOrDefault(key, 0.0);
    }

    @Scheduled(fixedDelay = 5000)
    void sample() {
        ACTIVE.forEach(status -> values.put("jobs." + status,
                jdbc.sql("SELECT count(*) FROM jobs WHERE status = ?").param(status).query(Double.class).single()));
        jdbc.sql("""
                SELECT (SELECT COALESCE(extract(epoch FROM now() - min(available_at)), 0) FROM jobs
                        WHERE status IN ('PENDING', 'RETRYING') AND kind = 'TASK' AND available_at <= now()) AS oldest,
                       (SELECT count(*) FROM outbox_events) AS outbox, count(*) AS workers,
                       COALESCE(sum(max_concurrency), 0) AS capacity, COALESCE(sum(active_count), 0) AS active
                FROM workers WHERE status = 'ONLINE'""").query().singleRow()
                .forEach((key, value) -> values.put(key, ((Number) value).doubleValue()));
    }
}
