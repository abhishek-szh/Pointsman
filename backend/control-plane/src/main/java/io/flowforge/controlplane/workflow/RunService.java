package io.flowforge.controlplane.workflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import io.flowforge.common.support.Json;
import io.flowforge.common.support.Traces;
import io.flowforge.common.workflow.RunEngine;
import io.flowforge.controlplane.audit.AuditService;
import io.flowforge.controlplane.security.CurrentUser;
import io.flowforge.controlplane.web.ApiException;
import io.flowforge.controlplane.web.CorrelationFilter;
import io.flowforge.controlplane.web.PageResponse;
import io.flowforge.controlplane.workflow.WorkflowDtos.GraphDto;
import io.flowforge.controlplane.workflow.WorkflowDtos.RunJob;
import io.flowforge.controlplane.workflow.WorkflowDtos.RunSummary;
import io.flowforge.controlplane.workflow.WorkflowDtos.RunView;
import java.sql.Types;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
class RunService {

    private static final String SUMMARY = """
            SELECT r.id, r.workflow_id, w.name AS workflow_name, v.version_number AS version, r.status, r.trigger_type, r.started_at, r.finished_at
            FROM workflow_runs r JOIN workflows w ON w.id = r.workflow_id JOIN workflow_versions v ON v.id = r.version_id
            WHERE r.organization_id = :org""";

    private final RunEngine engine;
    private final WorkflowService workflows;
    private final WorkflowVersionRepository versions;
    private final AuditService audit;
    private final JdbcClient jdbc;
    private final Json json;
    private final Traces traces;

    RunService(RunEngine engine, WorkflowService workflows, WorkflowVersionRepository versions, AuditService audit, JdbcClient jdbc, Json json,
               Traces traces) {
        this.engine = engine;
        this.workflows = workflows;
        this.versions = versions;
        this.audit = audit;
        this.jdbc = jdbc;
        this.json = json;
        this.traces = traces;
    }

    @PreAuthorize("hasRole('DEVELOPER')")
    RunEngine.Started start(CurrentUser user, UUID workflowId, JsonNode input, String idempotencyKey) {
        workflows.find(user, workflowId);
        if (input != null && !input.isObject()) {
            throw ApiException.invalid("input must be a JSON object");
        }
        RunEngine.Started started = engine.start(new RunEngine.StartRequest(user.organizationId(), workflowId,
                input == null ? JsonNodeFactory.instance.objectNode() : input, "MANUAL", idempotencyKey, CorrelationFilter.current(),
                traces.currentTraceParent()));
        if (started.created()) {
            audit.record(user, "RUN_STARTED", "workflow_run", started.runId(), Map.of("workflowId", workflowId));
        }
        return started;
    }

    @PreAuthorize("hasRole('VIEWER')")
    @Transactional(readOnly = true)
    PageResponse<RunSummary> list(CurrentUser user, UUID workflowId, Pageable page) {
        String filter = " AND (CAST(:workflow AS uuid) IS NULL OR r.workflow_id = :workflow)";
        List<RunSummary> items = jdbc.sql(SUMMARY + filter + " ORDER BY r.started_at DESC LIMIT :limit OFFSET :offset")
                .param("org", user.organizationId()).param("workflow", workflowId, Types.OTHER)
                .param("limit", page.getPageSize()).param("offset", page.getOffset()).query(RunSummary.class).list();
        long total = jdbc.sql("SELECT count(*) FROM workflow_runs r WHERE r.organization_id = :org" + filter)
                .param("org", user.organizationId()).param("workflow", workflowId, Types.OTHER).query(Long.class).single();
        return new PageResponse<>(items, page.getPageNumber(), page.getPageSize(), total);
    }

    @PreAuthorize("hasRole('VIEWER')")
    @Transactional(readOnly = true)
    RunView get(CurrentUser user, UUID runId) {
        RunSummary summary = jdbc.sql(SUMMARY + " AND r.id = :id").param("org", user.organizationId()).param("id", runId)
                .query(RunSummary.class).optional().orElseThrow(() -> ApiException.notFound("Run"));
        List<RunJob> jobs = jdbc.sql("""
                SELECT id, node_key, status, attempt, error_message, started_at, finished_at FROM jobs WHERE run_id = ? ORDER BY created_at, node_key""")
                .param(runId).query(RunJob.class).list();
        WorkflowVersion version = versions.findByWorkflowIdAndVersionNumber(summary.workflowId(), summary.version()).orElseThrow();
        return jdbc.sql("SELECT input, correlation_id FROM workflow_runs WHERE id = ?").param(runId)
                .query((rs, n) -> new RunView(summary, json.tree(rs.getString(1)), rs.getString(2), GraphDto.of(version), jobs)).single();
    }

    @PreAuthorize("hasRole('DEVELOPER')")
    void cancel(CurrentUser user, UUID runId) {
        get(user, runId);
        if (!engine.cancel(runId)) {
            throw ApiException.conflict("The run has already ended");
        }
        audit.record(user, "RUN_CANCELLED", "workflow_run", runId, Map.of());
    }

    /** Cancels every active run of a workflow. The definition itself stays as it is. */
    @PreAuthorize("hasRole('DEVELOPER')")
    int cancelAll(CurrentUser user, UUID workflowId) {
        workflows.find(user, workflowId);
        int cancelled = (int) jdbc.sql("SELECT id FROM workflow_runs WHERE workflow_id = ? AND status = 'RUNNING' ORDER BY id")
                .param(workflowId).query(UUID.class).list().stream().filter(engine::cancel).count();
        audit.record(user, "WORKFLOW_RUNS_CANCELLED", "workflow", workflowId, Map.of("runs", cancelled));
        return cancelled;
    }
}
