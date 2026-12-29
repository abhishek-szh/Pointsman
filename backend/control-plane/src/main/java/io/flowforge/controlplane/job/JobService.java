package io.flowforge.controlplane.job;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.flowforge.common.domain.Priority;
import io.flowforge.common.job.JobStore;
import io.flowforge.common.job.NewJob;
import io.flowforge.common.support.Json;
import io.flowforge.common.support.Traces;
import io.flowforge.common.workflow.NodeType;
import io.flowforge.controlplane.audit.AuditService;
import io.flowforge.controlplane.job.JobDtos.ExecutionView;
import io.flowforge.controlplane.job.JobDtos.JobFilter;
import io.flowforge.controlplane.job.JobDtos.JobSummary;
import io.flowforge.controlplane.job.JobDtos.JobView;
import io.flowforge.controlplane.job.JobDtos.LogView;
import io.flowforge.controlplane.job.JobDtos.SubmitRequest;
import io.flowforge.controlplane.security.CurrentUser;
import io.flowforge.controlplane.web.ApiException;
import io.flowforge.controlplane.web.CorrelationFilter;
import io.flowforge.controlplane.web.PageResponse;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Submission, inspection, cancellation and replay of jobs. Reads use SQL projections; {@link JobStore} owns all writes. */
@Service
@Transactional
class JobService {

    private static final int MAX_PAYLOAD_CHARS = 256 * 1024;
    private static final long DEFAULT_TIMEOUT_MS = 60_000;
    private static final String SUMMARY = """
            SELECT j.id, j.name, j.kind, j.task_type, j.status, j.priority, q.name AS queue_name, j.attempt, j.max_attempts, j.run_id,
                   j.error_code, j.error_message, j.available_at, j.created_at, j.started_at, j.finished_at
            FROM jobs j JOIN queues q ON q.id = j.queue_id WHERE j.organization_id = :org""";

    private final JobStore store;
    private final QueueCapacity capacity;
    private final AuditService audit;
    private final JdbcClient jdbc;
    private final Json json;
    private final Traces traces;

    JobService(JobStore store, QueueCapacity capacity, AuditService audit, JdbcClient jdbc, Json json, Traces traces) {
        this.store = store;
        this.capacity = capacity;
        this.audit = audit;
        this.jdbc = jdbc;
        this.json = json;
        this.traces = traces;
    }

    @PreAuthorize("hasRole('DEVELOPER')")
    JobStore.Submission submit(CurrentUser user, SubmitRequest request, String idempotencyKey) {
        JsonNode config = request.payload() == null ? JsonNodeFactory.instance.objectNode() : request.payload();
        if (!config.isObject()) {
            throw ApiException.invalid("payload must be a JSON object");
        }
        if (json.write(config).length() > MAX_PAYLOAD_CHARS) {
            throw ApiException.invalid("payload is larger than 256 KB. Store the data elsewhere and pass a reference.");
        }
        capacity.require(user.organizationId(), request.queueId());
        ObjectNode payload = JsonNodeFactory.instance.objectNode();
        payload.set("config", config);
        payload.putObject("input");
        payload.putObject("upstream");
        return store.submit(new NewJob(user.organizationId(), null, null, NodeType.TASK,
                request.name() == null || request.name().isBlank() ? request.taskType() : request.name(), request.taskType(),
                request.queueId(), request.retryPolicyId(), request.priority() == null ? Priority.NORMAL : request.priority(), payload,
                request.timeoutMs() == null ? DEFAULT_TIMEOUT_MS : request.timeoutMs(), request.runAt(), null, idempotencyKey,
                CorrelationFilter.current(), traces.currentTraceParent()));
    }

    @PreAuthorize("hasRole('VIEWER')")
    @Transactional(readOnly = true)
    PageResponse<JobSummary> list(CurrentUser user, JobFilter filter, Pageable page) {
        StringBuilder where = new StringBuilder();
        Map<String, Object> params = new HashMap<>(Map.of("org", user.organizationId()));
        if (filter.status() != null && !filter.status().isEmpty()) {
            where.append(" AND j.status IN (:status)");
            params.put("status", filter.status().stream().map(Enum::name).toList());
        }
        if (filter.priority() != null) {
            where.append(" AND j.priority = :priority");
            params.put("priority", filter.priority().name());
        }
        if (filter.taskType() != null && !filter.taskType().isBlank()) {
            where.append(" AND j.task_type = :taskType");
            params.put("taskType", filter.taskType());
        }
        if (filter.queueId() != null) {
            where.append(" AND j.queue_id = :queueId");
            params.put("queueId", filter.queueId());
        }
        if (filter.workerId() != null) {
            where.append(" AND j.assigned_worker_id = :workerId");
            params.put("workerId", filter.workerId());
        }
        if (filter.search() != null && !filter.search().isBlank()) {
            where.append(" AND (j.name ILIKE :search OR j.id::text = :exact OR j.correlation_id = :exact)");
            params.put("search", "%" + filter.search().trim().replaceAll("([\\\\%_])", "\\\\$1") + "%");
            params.put("exact", filter.search().trim());
        }
        long total = jdbc.sql("SELECT count(*) FROM jobs j WHERE j.organization_id = :org" + where).params(params).query(Long.class).single();
        params.put("limit", page.getPageSize());
        params.put("offset", page.getOffset());
        List<JobSummary> items = jdbc.sql(SUMMARY + where + " ORDER BY j.created_at DESC, j.id LIMIT :limit OFFSET :offset").params(params)
                .query(JobSummary.class).list();
        return new PageResponse<>(items, page.getPageNumber(), page.getPageSize(), total);
    }

    @PreAuthorize("hasRole('VIEWER')")
    @Transactional(readOnly = true)
    JobView get(CurrentUser user, UUID id) {
        JobSummary summary = jdbc.sql(SUMMARY + " AND j.id = :id").param("org", user.organizationId()).param("id", id)
                .query(JobSummary.class).optional().orElseThrow(() -> ApiException.notFound("Job"));
        List<ExecutionView> executions = jdbc.sql("""
                SELECT e.id, e.attempt, e.status, e.worker_id, w.name AS worker_name, e.started_at, e.finished_at, e.lease_expires_at,
                       e.error_code, e.error_message
                FROM job_executions e JOIN workers w ON w.id = e.worker_id WHERE e.job_id = ? ORDER BY e.attempt""")
                .param(id).query(ExecutionView.class).list();
        return jdbc.sql("SELECT * FROM jobs WHERE id = ?").param(id).query((rs, n) -> new JobView(summary, json.tree(rs.getString("payload")),
                json.tree(rs.getString("result")), rs.getString("correlation_id"), rs.getString("idempotency_key"), rs.getLong("timeout_ms"),
                rs.getBoolean("cancel_requested"), executions)).single();
    }

    /** @param after id of the last entry already seen, for polling */
    @PreAuthorize("hasRole('VIEWER')")
    @Transactional(readOnly = true)
    List<LogView> logs(CurrentUser user, UUID id, long after) {
        requireOwned(user, id);
        return jdbc.sql("SELECT id, attempt, level, message, created_at FROM execution_logs WHERE job_id = ? AND id > ? ORDER BY id LIMIT 1000")
                .params(id, after).query(LogView.class).list();
    }

    @PreAuthorize("hasRole('DEVELOPER')")
    void cancel(CurrentUser user, UUID id) {
        requireOwned(user, id);
        if (!store.cancel(id)) {
            throw ApiException.conflict("The job has already ended");
        }
        audit.record(user, "JOB_CANCELLED", "job", id, Map.of());
    }

    @PreAuthorize("hasRole('DEVELOPER')")
    void replay(CurrentUser user, UUID id) {
        requireOwned(user, id);
        if (!store.replay(id)) {
            throw ApiException.conflict("Only failed jobs can be replayed, and only while their run is not cancelled");
        }
        audit.record(user, "JOB_REPLAYED", "job", id, Map.of());
    }

    private void requireOwned(CurrentUser user, UUID id) {
        if (jdbc.sql("SELECT 1 FROM jobs WHERE id = ? AND organization_id = ?").params(id, user.organizationId()).query().listOfRows().isEmpty()) {
            throw ApiException.notFound("Job");
        }
    }
}
