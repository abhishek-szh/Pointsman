package io.flowforge.scheduler;

import io.flowforge.common.domain.JobStatus;
import io.flowforge.common.job.ExecutionStore;
import io.flowforge.common.job.ExecutionStore.Failure;
import io.flowforge.common.messaging.Outbox;
import io.flowforge.common.messaging.WorkerEvent;
import io.flowforge.common.support.Json;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** Finds work whose worker disappeared, hangs or never received it, and puts it back into circulation. */
@Component
class Recovery {

    private record Expired(UUID id, UUID jobId, UUID organizationId, UUID workerId, String workerName, int attempt, boolean leaseExpired) {
    }

    private static final Logger log = LoggerFactory.getLogger(Recovery.class);

    private final JdbcClient jdbc;
    private final ExecutionStore executions;
    private final Outbox outbox;
    private final Json json;
    private final TransactionTemplate transaction;
    private final SchedulerProperties properties;
    private final MeterRegistry meters;

    Recovery(JdbcClient jdbc, ExecutionStore executions, Outbox outbox, Json json, TransactionTemplate transaction,
             SchedulerProperties properties, MeterRegistry meters) {
        this.jdbc = jdbc;
        this.executions = executions;
        this.outbox = outbox;
        this.json = json;
        this.transaction = transaction;
        this.properties = properties;
        this.meters = meters;
    }

    /** Ends attempts whose lease ran out, or that exceed their timeout although the worker still renews. */
    @Scheduled(fixedDelayString = "${flowforge.scheduler.recovery-interval}")
    void recoverAbandonedExecutions() {
        List<UUID> candidates = jdbc.sql("""
                SELECT id FROM job_executions WHERE status = 'RUNNING' AND (lease_expires_at < now() OR deadline_at < now())
                ORDER BY lease_expires_at LIMIT 500""").query(UUID.class).list();
        candidates.forEach(id -> transaction.executeWithoutResult(tx -> jdbc.sql("""
                SELECT e.id, e.job_id, e.organization_id, e.worker_id, w.name AS worker_name, e.attempt, e.lease_expires_at < now() AS lease_expired
                FROM job_executions e JOIN workers w ON w.id = e.worker_id
                WHERE e.id = ? AND e.status = 'RUNNING' AND (e.lease_expires_at < now() OR e.deadline_at < now())
                FOR UPDATE OF e SKIP LOCKED""").param(id).query(Expired.class).optional().ifPresent(this::recover)));
    }

    private void recover(Expired e) {
        Failure failure = e.leaseExpired()
                ? new Failure(JobStatus.FAILED, "LEASE_EXPIRED", "Worker " + e.workerName() + " stopped responding", true)
                : new Failure(JobStatus.TIMED_OUT, "TIMEOUT", "Worker " + e.workerName() + " did not stop the task in time", true);
        executions.fail(e.id(), failure).ifPresent(status -> {
            jdbc.sql("""
                    INSERT INTO audit_events (id, organization_id, action, resource_type, resource_id, details)
                    VALUES (?, ?, 'JOB_RECOVERED', 'job', ?, CAST(? AS jsonb))""")
                    .params(UUID.randomUUID(), e.organizationId(), e.jobId().toString(), json.write(Map.of("attempt", e.attempt(),
                            "workerId", e.workerId(), "reason", failure.code(), "newStatus", status))).update();
            meters.counter("flowforge.recovery.executions", "reason", failure.code()).increment();
            log.warn("Recovered job {} from worker {} ({}), now {}", e.jobId(), e.workerId(), failure.code(), status);
        });
    }

    /** Covers lost messages, consumers that gave up and workers that died before claiming. A late message no longer matches the dispatch id. */
    @Scheduled(fixedDelayString = "${flowforge.scheduler.recovery-interval}")
    void requeueUnclaimedJobs() {
        List<UUID> requeued = jdbc.sql("""
                UPDATE jobs SET status = 'PENDING', dispatch_id = NULL, assigned_worker_id = NULL
                WHERE id IN (SELECT id FROM jobs WHERE status = 'QUEUED'
                               AND (queued_at < now() - :timeout * interval '1 millisecond'
                                    OR assigned_worker_id IN (SELECT id FROM workers WHERE status = 'OFFLINE'))
                             ORDER BY queued_at LIMIT 500 FOR UPDATE SKIP LOCKED) AND status = 'QUEUED'
                RETURNING id""").param("timeout", properties.queuedTimeout().toMillis()).query(UUID.class).list();
        if (!requeued.isEmpty()) {
            meters.counter("flowforge.recovery.requeued").increment(requeued.size());
            log.warn("Requeued {} jobs that no worker had claimed: {}", requeued.size(), requeued);
        }
    }

    @Scheduled(fixedDelayString = "${flowforge.scheduler.recovery-interval}")
    void markLostWorkers() {
        transaction.executeWithoutResult(tx -> jdbc.sql("""
                UPDATE workers SET status = 'OFFLINE', active_count = 0
                WHERE status <> 'OFFLINE' AND last_heartbeat_at < now() - :timeout * interval '1 millisecond' RETURNING id, name""")
                .param("timeout", properties.workerTimeout().toMillis())
                .query((rs, n) -> WorkerEvent.of(rs.getObject(1, UUID.class), rs.getString(2), WorkerEvent.Type.LOST)).list()
                .forEach(event -> {
                    outbox.workerEvent(event);
                    log.warn("Worker {} ({}) is lost", event.name(), event.workerId());
                }));
    }
}
