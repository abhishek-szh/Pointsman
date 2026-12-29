package io.pointsman.scheduler;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.pointsman.common.domain.Priority;
import io.pointsman.common.messaging.JobMessage;
import io.pointsman.common.messaging.Outbox;
import io.pointsman.common.messaging.Topics;
import io.pointsman.common.support.Json;
import io.pointsman.scheduler.Fleet.Target;
import io.pointsman.scheduler.Fleet.Worker;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Hands due jobs to workers. Jobs wait in PostgreSQL until a worker has room, so priorities, limits and pauses apply
 * until the last moment and Kafka never holds a long backlog.
 */
@Component
class Dispatcher {

    private record Queue(UUID id, Integer maxConcurrency, Integer rateLimitPerMinute, double rateTokens, double sinceRefill) {
    }

    private record DueJob(UUID id, UUID organizationId, String taskType, Priority priority, int attempt, String correlationId, String traceParent) {
    }

    private static final int MAX_PER_QUEUE = 500;

    private final JdbcClient jdbc;
    private final Outbox outbox;
    private final Json json;
    private final TransactionTemplate transaction;
    private final SchedulerProperties properties;
    private final Counter dispatched;

    Dispatcher(JdbcClient jdbc, Outbox outbox, Json json, TransactionTemplate transaction, SchedulerProperties properties, MeterRegistry meters) {
        this.jdbc = jdbc;
        this.outbox = outbox;
        this.json = json;
        this.transaction = transaction;
        this.properties = properties;
        this.dispatched = meters.counter("pointsman.jobs.dispatched");
    }

    @Scheduled(fixedDelay = 50)
    void dispatch() {
        int count;
        do {
            count = dispatchRound();
            dispatched.increment(count);
        } while (count > 0);
    }

    /** Serves every queue with due work once. Free capacity is divided between them, longest-unserved first. */
    int dispatchRound() {
        List<UUID> queues = jdbc.sql("""
                SELECT q.id FROM queues q
                WHERE NOT q.paused AND EXISTS (SELECT 1 FROM jobs j WHERE j.queue_id = q.id AND j.kind = 'TASK'
                                                 AND j.status IN ('PENDING', 'RETRYING') AND j.available_at <= now())
                ORDER BY q.last_dispatched_at LIMIT 100""").query(UUID.class).list();
        if (queues.isEmpty()) {
            return 0;
        }
        Fleet fleet = loadFleet();
        int total = 0;
        for (int i = 0; i < queues.size() && fleet.free() > 0; i++) {
            UUID queueId = queues.get(i);
            int share = Math.ceilDiv(fleet.free(), queues.size() - i);
            Integer count = transaction.execute(tx -> dispatchQueue(queueId, fleet, Math.min(share, MAX_PER_QUEUE)));
            total += count == null ? 0 : count;
        }
        return total;
    }

    private int dispatchQueue(UUID queueId, Fleet fleet, int share) {
        // NO KEY: a plain FOR UPDATE would block every insert into jobs, whose foreign key check locks the queue row.
        Optional<Queue> locked = jdbc.sql("""
                SELECT id, max_concurrency, rate_limit_per_minute, rate_tokens,
                       extract(epoch FROM clock_timestamp() - rate_refilled_at)::double precision AS since_refill
                FROM queues WHERE id = ? AND NOT paused FOR NO KEY UPDATE SKIP LOCKED""").param(queueId).query(Queue.class).optional();
        if (locked.isEmpty()) {
            return 0; // another scheduler is serving this queue
        }
        Queue queue = locked.get();
        TokenBucket bucket = queue.rateLimitPerMinute() == null ? null
                : new TokenBucket(queue.rateTokens(), queue.rateLimitPerMinute()).refill(queue.sinceRefill());
        int budget = Math.min(share, bucket == null ? share : bucket.available());
        if (queue.maxConcurrency() != null) {
            int inFlight = jdbc.sql("SELECT count(*) FROM jobs WHERE queue_id = ? AND status IN ('QUEUED', 'RUNNING')")
                    .param(queueId).query(Integer.class).single();
            budget = Math.min(budget, queue.maxConcurrency() - inFlight);
        }
        Set<String> types = fleet.acceptedTypes();
        if (budget <= 0 || types.isEmpty()) {
            return 0; // the bucket keeps refilling from the stored timestamp
        }
        int count = 0;
        for (DueJob job : dueJobs(queueId, types, budget)) {
            count += send(job, fleet) ? 1 : 0;
        }
        if (count > 0) {
            Double tokens = bucket == null ? null : Double.valueOf(bucket.take(count).tokens());
            jdbc.sql("""
                    UPDATE queues SET last_dispatched_at = clock_timestamp(), rate_tokens = COALESCE(:tokens, rate_tokens),
                                      rate_refilled_at = clock_timestamp() WHERE id = :id""")
                    .param("tokens", tokens, java.sql.Types.DOUBLE).param("id", queueId).update();
        }
        return count;
    }

    private List<DueJob> dueJobs(UUID queueId, Set<String> types, int limit) {
        return jdbc.sql("""
                SELECT j.id, j.organization_id, j.task_type, j.priority, j.attempt, j.correlation_id, j.trace_parent FROM jobs j
                WHERE j.queue_id = :queue AND j.kind = 'TASK' AND j.status IN ('PENDING', 'RETRYING') AND j.available_at <= now()
                  AND j.task_type IN (:types)
                  AND NOT EXISTS (SELECT 1 FROM workflow_runs r JOIN workflows w ON w.id = r.workflow_id
                                  WHERE r.id = j.run_id AND w.status = 'PAUSED')
                ORDER BY j.dispatch_order LIMIT :limit FOR UPDATE OF j SKIP LOCKED""")
                .param("queue", queueId).param("types", types).param("limit", limit).query(DueJob.class).list();
    }

    private boolean send(DueJob job, Fleet fleet) {
        String topic = Topics.forDispatch(job.priority(), job.attempt() > 0);
        Optional<Target> target = fleet.pick(job.taskType(), topic);
        target.ifPresent(t -> {
            UUID dispatchId = UUID.randomUUID();
            jdbc.sql("UPDATE jobs SET status = 'QUEUED', dispatch_id = ?, assigned_worker_id = ?, queued_at = now() WHERE id = ?")
                    .params(dispatchId, t.workerId(), job.id()).update();
            outbox.job(topic, t.partition(), new JobMessage(JobMessage.VERSION, job.id(), dispatchId, job.organizationId(), job.taskType(),
                    job.priority(), job.correlationId()), job.traceParent());
        });
        return target.isPresent();
    }

    private Fleet loadFleet() {
        ObjectMapper mapper = json.mapper();
        List<Worker> workers = jdbc.sql("""
                SELECT id, task_types, max_concurrency, partitions FROM workers
                WHERE status = 'ONLINE' AND last_heartbeat_at > now() - :timeout * interval '1 millisecond'""")
                .param("timeout", properties.workerTimeout().toMillis())
                .query((rs, n) -> {
                    int max = rs.getInt("max_concurrency");
                    Map<String, List<Integer>> partitions = mapper.convertValue(json.tree(rs.getString("partitions")), new TypeReference<>() { });
                    return new Worker(rs.getObject("id", UUID.class), Set.of((String[]) rs.getArray("task_types").getArray()), max,
                            (int) Math.ceil(max * properties.prefetchFactor()), partitions);
                }).list();
        Map<UUID, Integer> inFlight = new HashMap<>();
        jdbc.sql("""
                SELECT assigned_worker_id, count(*) FROM jobs
                WHERE status IN ('QUEUED', 'RUNNING') AND assigned_worker_id IS NOT NULL GROUP BY 1""")
                .query(rs -> {
                    inFlight.put(rs.getObject(1, UUID.class), rs.getInt(2));
                });
        return new Fleet(workers, inFlight);
    }
}
