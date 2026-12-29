package io.pointsman.common.job;

import com.fasterxml.jackson.databind.JsonNode;
import io.pointsman.common.domain.JobStatus;
import io.pointsman.common.domain.RetrySettings;
import io.pointsman.common.support.Json;
import java.sql.Types;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Ownership of attempts. The execution id doubles as fencing token: every write requires the execution to be RUNNING
 * still, so a worker that lost its lease cannot overwrite the outcome decided by recovery or by a later attempt.
 */
@Component
@Transactional
public class ExecutionStore {

    public record Claim(UUID executionId, UUID jobId, UUID organizationId, String name, String taskType, JsonNode payload,
                        int attempt, long timeoutMs, String correlationId, double queueLatencySeconds) {
    }

    public record Renewal(UUID executionId, boolean cancelRequested) {
    }

    /** @param status FAILED, TIMED_OUT or CANCELLED */
    public record Failure(JobStatus status, String code, String message, boolean retryable) {
    }

    private final JdbcClient jdbc;
    private final JobStore jobs;
    private final Json json;

    public ExecutionStore(JdbcClient jdbc, JobStore jobs, Json json) {
        this.jdbc = jdbc;
        this.jobs = jobs;
        this.json = json;
    }

    /**
     * Takes ownership of a queued job.
     *
     * @param dispatchId hand-off the caller was told about; a duplicate or outdated message does not match
     * @return empty if the job is no longer available under that hand-off
     */
    public Optional<Claim> claim(UUID jobId, UUID dispatchId, UUID workerId, Duration lease, Duration timeoutGrace) {
        UUID executionId = UUID.randomUUID();
        Optional<Claim> claim = jdbc.sql("""
                UPDATE jobs SET status = 'RUNNING', attempt = attempt + 1, assigned_worker_id = :worker,
                                started_at = now(), finished_at = NULL
                WHERE id = :id AND dispatch_id = :dispatchId AND status IN (:from)
                RETURNING *, extract(epoch FROM now() - available_at) AS latency""")
                .param("worker", workerId).param("id", jobId).param("dispatchId", dispatchId)
                .param("from", JobStatus.sources(JobStatus.RUNNING))
                .query((rs, n) -> new Claim(executionId, jobId, rs.getObject("organization_id", UUID.class), rs.getString("name"),
                        rs.getString("task_type"), json.tree(rs.getString("payload")), rs.getInt("attempt"),
                        rs.getLong("timeout_ms"), rs.getString("correlation_id"), rs.getDouble("latency")))
                .optional();
        claim.ifPresent(c -> jdbc.sql("""
                INSERT INTO job_executions (id, job_id, organization_id, attempt, worker_id, status, lease_expires_at, deadline_at)
                VALUES (:id, :job, :org, :attempt, :worker, 'RUNNING', now() + :lease * interval '1 millisecond',
                        now() + :deadline * interval '1 millisecond')""")
                .param("id", executionId).param("job", jobId).param("org", c.organizationId()).param("attempt", c.attempt())
                .param("worker", workerId).param("lease", lease.toMillis())
                .param("deadline", c.timeoutMs() + timeoutGrace.toMillis())
                .update());
        return claim;
    }

    /** Puts a queued job back because the worker that received it has no room or cannot run its type. */
    public boolean handBack(UUID jobId, UUID dispatchId) {
        return jdbc.sql("""
                UPDATE jobs SET status = 'PENDING', assigned_worker_id = NULL, dispatch_id = NULL
                WHERE id = ? AND dispatch_id = ? AND status = 'QUEUED'""").params(jobId, dispatchId).update() == 1;
    }

    /**
     * Extends the leases of the given executions.
     *
     * @return the executions still owned; anything missing has been taken away and must be stopped
     */
    public List<Renewal> renew(Collection<UUID> executionIds, Duration lease) {
        if (executionIds.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("""
                UPDATE job_executions e SET lease_expires_at = now() + :lease * interval '1 millisecond'
                FROM jobs j WHERE j.id = e.job_id AND e.id IN (:ids) AND e.status = 'RUNNING'
                RETURNING e.id, j.cancel_requested""")
                .param("lease", lease.toMillis()).param("ids", executionIds)
                .query((rs, n) -> new Renewal(rs.getObject(1, UUID.class), rs.getBoolean(2))).list();
    }

    /** @return false if ownership was lost and the result has been discarded */
    public boolean succeed(UUID executionId, JsonNode result) {
        Optional<UUID> job = finish(executionId, JobStatus.SUCCEEDED, null, null);
        job.ifPresent(id -> {
            requireOne(jdbc.sql("""
                    UPDATE jobs SET status = 'SUCCEEDED', result = CAST(:result AS jsonb), finished_at = now(),
                                    error_code = NULL, error_message = NULL
                    WHERE id = :id AND status = 'RUNNING'""").param("result", json.write(result)).param("id", id).update(), id);
            jobs.publishState(id);
        });
        return job.isPresent();
    }

    /**
     * Ends an attempt unsuccessfully and decides what happens to the job: retry with backoff, dead letter, or a final
     * failure. Also used by recovery for attempts whose worker disappeared.
     *
     * @return resulting job status, or empty if the attempt had already been ended by someone else
     */
    public Optional<JobStatus> fail(UUID executionId, Failure failure) {
        String message = JobStore.truncate(failure.message(), 2000);
        return finish(executionId, failure.status(), failure.code(), message).map(jobId -> {
            record Row(int attempt, int retryLimit, boolean cancelRequested, RetrySettings retry) {
            }
            Row row = jdbc.sql("SELECT * FROM jobs WHERE id = ? FOR UPDATE").param(jobId)
                    .query((rs, n) -> new Row(rs.getInt("attempt"), rs.getInt("retry_limit"), rs.getBoolean("cancel_requested"),
                            new RetrySettings(rs.getInt("max_attempts"), rs.getLong("initial_delay_ms"),
                                    rs.getDouble("multiplier"), rs.getLong("max_delay_ms"), rs.getBoolean("dead_letter"))))
                    .single();
            JobStatus next = row.cancelRequested() || failure.status() == JobStatus.CANCELLED
                    ? JobStatus.CANCELLED
                    : row.retry().afterFailure(failure.status(), row.attempt(), failure.retryable());
            // Count from the latest replay, so a replayed job starts with short delays again.
            int attemptsBeforeReplay = row.retry().maxAttempts() - row.retryLimit();
            Duration delay = next == JobStatus.RETRYING
                    ? row.retry().backoff(row.attempt() - attemptsBeforeReplay, ThreadLocalRandom.current().nextDouble()) : Duration.ZERO;
            requireOne(jdbc.sql("""
                    UPDATE jobs SET status = :next, error_code = :code, error_message = :message,
                                    available_at = CASE WHEN :next = 'RETRYING' THEN now() + :delay * interval '1 millisecond' ELSE available_at END,
                                    finished_at = CASE WHEN :next = 'RETRYING' THEN NULL ELSE now() END
                    WHERE id = :id AND status IN (:from)""")
                    .param("next", next.name()).param("code", failure.code(), Types.VARCHAR).param("message", message, Types.VARCHAR)
                    .param("delay", delay.toMillis()).param("id", jobId).param("from", JobStatus.sources(next)).update(), jobId);
            jobs.log(jobId, next == JobStatus.RETRYING ? "WARN" : "ERROR", switch (next) {
                case RETRYING -> "Attempt %d failed (%s): %s. Retrying in %d ms".formatted(row.attempt(), failure.code(), message, delay.toMillis());
                case CANCELLED -> "Cancelled during attempt " + row.attempt();
                default -> "Attempt %d failed (%s): %s. No attempts left, job is %s".formatted(row.attempt(), failure.code(), message, next);
            });
            jobs.publishState(jobId);
            return next;
        });
    }

    private Optional<UUID> finish(UUID executionId, JobStatus status, String code, String message) {
        return jdbc.sql("""
                UPDATE job_executions SET status = :status, finished_at = now(), error_code = :code, error_message = :message
                WHERE id = :id AND status = 'RUNNING' RETURNING job_id""")
                .param("status", status.name()).param("code", code, Types.VARCHAR).param("message", message, Types.VARCHAR)
                .param("id", executionId).query(UUID.class).optional();
    }

    private static void requireOne(int updated, UUID jobId) {
        if (updated != 1) {
            // rolls the whole transaction back; the execution stays RUNNING and recovery will look at it
            throw new IllegalStateException("Job " + jobId + " is not RUNNING although its execution was");
        }
    }
}
