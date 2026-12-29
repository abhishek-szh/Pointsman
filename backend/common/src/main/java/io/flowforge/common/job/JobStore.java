package io.flowforge.common.job;

import com.fasterxml.jackson.databind.JsonNode;
import io.flowforge.common.domain.JobStatus;
import io.flowforge.common.messaging.JobEvent;
import io.flowforge.common.messaging.Outbox;
import io.flowforge.common.support.Json;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Creates jobs and applies the state changes that happen outside a worker's attempt. */
@Component
@Transactional
public class JobStore {

    /** @param created false if the idempotency key had been used before and {@code jobId} is the earlier job */
    public record Submission(UUID jobId, boolean created) {
    }

    private final JdbcClient jdbc;
    private final Outbox outbox;
    private final Json json;

    public JobStore(JdbcClient jdbc, Outbox outbox, Json json) {
        this.jdbc = jdbc;
        this.outbox = outbox;
        this.json = json;
    }

    /** Stores a job as PENDING. Repeating an idempotency key or a (run, node) pair creates nothing. */
    public Submission submit(NewJob job) {
        UUID id = UUID.randomUUID();
        int inserted = jdbc.sql("""
                INSERT INTO jobs (id, organization_id, run_id, node_key, kind, name, task_type, queue_id, payload, status,
                                  priority, max_attempts, retry_limit, initial_delay_ms, multiplier, max_delay_ms,
                                  dead_letter, timeout_ms, available_at, idempotency_key, correlation_id, trace_parent)
                SELECT :id, :org, :runId, :nodeKey, :kind, :name, :taskType, q.id, CAST(:payload AS jsonb), 'PENDING',
                       :priority, p.max_attempts, p.max_attempts, p.initial_delay_ms, p.multiplier, p.max_delay_ms,
                       p.dead_letter, :timeoutMs,
                       COALESCE(:runAt, now()) + :delayMs * interval '1 millisecond', :idempotencyKey, :correlationId, :traceParent
                FROM queues q JOIN retry_policies p ON p.organization_id = q.organization_id
                WHERE q.organization_id = :org
                  AND CASE WHEN CAST(:queueId AS uuid) IS NULL THEN q.name = 'default' ELSE q.id = :queueId END
                  AND CASE WHEN CAST(:policyId AS uuid) IS NULL THEN p.name = 'default' ELSE p.id = :policyId END
                ON CONFLICT DO NOTHING""")
                .param("id", id).param("org", job.organizationId())
                .param("runId", job.runId(), Types.OTHER).param("nodeKey", job.nodeKey(), Types.VARCHAR)
                .param("kind", job.kind().name()).param("name", job.name())
                .param("taskType", job.taskType(), Types.VARCHAR)
                .param("queueId", job.queueId(), Types.OTHER).param("policyId", job.retryPolicyId(), Types.OTHER)
                .param("payload", json.write(job.payload())).param("priority", job.priority().name())
                .param("timeoutMs", job.timeoutMs())
                .param("runAt", job.runAt() == null ? null : utc(job.runAt()), Types.TIMESTAMP_WITH_TIMEZONE)
                .param("delayMs", job.delay() == null ? 0L : job.delay().toMillis())
                .param("idempotencyKey", job.idempotencyKey(), Types.VARCHAR)
                .param("correlationId", job.correlationId()).param("traceParent", job.traceParent(), Types.VARCHAR)
                .update();
        if (inserted == 1) {
            return new Submission(id, true);
        }
        return new Submission(findExisting(job)
                .orElseThrow(() -> new NoSuchElementException("Queue or retry policy does not exist")), false);
    }

    private Optional<UUID> findExisting(NewJob job) {
        if (job.runId() != null) {
            return jdbc.sql("SELECT id FROM jobs WHERE run_id = ? AND node_key = ?")
                    .params(job.runId(), job.nodeKey()).query(UUID.class).optional();
        }
        return job.idempotencyKey() == null ? Optional.empty()
                : jdbc.sql("SELECT id FROM jobs WHERE organization_id = ? AND idempotency_key = ?")
                        .params(job.organizationId(), job.idempotencyKey()).query(UUID.class).optional();
    }

    /** Completes a node the platform handles itself (condition or elapsed delay). */
    public boolean completeControlNode(UUID jobId, JsonNode result) {
        return jdbc.sql("""
                UPDATE jobs SET status = 'SUCCEEDED', result = CAST(:result AS jsonb), started_at = COALESCE(started_at, now()),
                                finished_at = now()
                WHERE id = :id AND kind <> 'TASK' AND status IN (:from)""")
                .param("result", json.write(result)).param("id", jobId).param("from", JobStatus.sources(JobStatus.SUCCEEDED))
                .update() == 1;
    }

    /** Fails a condition that cannot be evaluated. The planner has just created the job in this transaction. */
    public void failControlNode(UUID jobId, String message) {
        jdbc.sql("""
                UPDATE jobs SET status = 'FAILED', started_at = now(), finished_at = now(), error_code = 'CONDITION_ERROR',
                                error_message = :message
                WHERE id = :id AND kind = 'CONDITION' AND status = 'PENDING'""")
                .param("message", truncate(message, 2000)).param("id", jobId).update();
        publishState(jobId);
    }

    /**
     * Cancels a job. Waiting jobs stop at once; a running one is flagged, and its worker interrupts it on the next
     * heartbeat.
     *
     * @return false if the job had already ended
     */
    public boolean cancel(UUID jobId) {
        String status = jdbc.sql("SELECT status FROM jobs WHERE id = ? FOR UPDATE").param(jobId).query(String.class).single();
        if (JobStatus.valueOf(status).isTerminal()) {
            return false;
        }
        if (status.equals(JobStatus.RUNNING.name())) {
            jdbc.sql("UPDATE jobs SET cancel_requested = true WHERE id = ?").param(jobId).update();
            return true;
        }
        jdbc.sql("""
                UPDATE jobs SET status = 'CANCELLED', cancel_requested = true, finished_at = now(), error_code = 'CANCELLED',
                                error_message = 'Cancelled before it started' WHERE id = ?""").param(jobId).update();
        publishState(jobId);
        return true;
    }

    /**
     * Returns a finished, unsuccessful job to the queue with a fresh allowance of attempts, reopening its run.
     *
     * @return false if the job is not in a replayable state
     */
    public boolean replay(UUID jobId) {
        // Same lock order as RunEngine.advance: run first, then jobs.
        jdbc.sql("SELECT r.id FROM workflow_runs r JOIN jobs j ON j.run_id = r.id WHERE j.id = ? FOR NO KEY UPDATE OF r")
                .param(jobId).query(UUID.class).optional();
        boolean replayed = jdbc.sql("""
                UPDATE jobs SET status = 'PENDING', max_attempts = attempt + retry_limit, available_at = now(),
                                cancel_requested = false, finished_at = NULL, error_code = NULL, error_message = NULL
                WHERE id = :id AND kind = 'TASK' AND status IN (:from)
                  AND NOT EXISTS (SELECT 1 FROM workflow_runs r WHERE r.id = jobs.run_id AND r.status NOT IN ('RUNNING', 'FAILED'))""")
                .param("id", jobId).param("from", JobStatus.sources(JobStatus.PENDING).stream().filter(s -> !s.equals("QUEUED")).toList())
                .update() == 1;
        if (replayed) {
            jdbc.sql("""
                    UPDATE workflow_runs SET status = 'RUNNING', finished_at = NULL, updated_at = now()
                    WHERE id = (SELECT run_id FROM jobs WHERE id = ?) AND status = 'FAILED'""").param(jobId).update();
        }
        return replayed;
    }

    /** Announces the current state of a job to the orchestrator and to dashboards. */
    void publishState(UUID jobId) {
        jdbc.sql("""
                SELECT id, run_id, organization_id, name, status, attempt, error_code, error_message, correlation_id, trace_parent
                FROM jobs WHERE id = ?""").param(jobId)
                .query((rs, n) -> {
                    outbox.jobEvent(new JobEvent(JobEvent.VERSION, rs.getObject("id", UUID.class), rs.getObject("run_id", UUID.class),
                            rs.getObject("organization_id", UUID.class), rs.getString("name"), JobStatus.valueOf(rs.getString("status")),
                            rs.getInt("attempt"), rs.getString("error_code"), rs.getString("error_message"),
                            rs.getString("correlation_id"), Instant.now()), rs.getString("trace_parent"));
                    return jobId;
                }).single();
    }

    public void log(UUID jobId, String level, String message) {
        jdbc.sql("""
                INSERT INTO execution_logs (organization_id, job_id, attempt, level, message)
                SELECT organization_id, id, attempt, :level, :message FROM jobs WHERE id = :id""")
                .param("level", level).param("message", truncate(message, 4000)).param("id", jobId).update();
    }

    static String truncate(String text, int max) {
        return text == null || text.length() <= max ? text : text.substring(0, max);
    }

    public static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
