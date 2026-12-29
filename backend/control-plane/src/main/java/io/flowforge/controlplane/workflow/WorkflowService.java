package io.flowforge.controlplane.workflow;

import io.flowforge.common.workflow.GraphValidator;
import io.flowforge.common.workflow.GraphValidator.Code;
import io.flowforge.common.workflow.GraphValidator.Problem;
import io.flowforge.controlplane.audit.AuditService;
import io.flowforge.controlplane.security.CurrentUser;
import io.flowforge.controlplane.web.ApiException;
import io.flowforge.controlplane.workflow.WorkflowDtos.GraphDto;
import io.flowforge.controlplane.workflow.WorkflowDtos.NodeDto;
import io.flowforge.controlplane.workflow.WorkflowDtos.ValidationResult;
import io.flowforge.controlplane.workflow.WorkflowDtos.VersionView;
import io.flowforge.controlplane.workflow.WorkflowDtos.WorkflowRequest;
import io.flowforge.controlplane.workflow.WorkflowDtos.WorkflowSummary;
import io.flowforge.controlplane.workflow.WorkflowDtos.WorkflowView;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Editing and life cycle of workflow definitions. */
@Service
@Transactional
class WorkflowService {

    /** A draft may be saved half configured. These problems are only checked on activation. */
    private static final Set<Code> TOLERATED_IN_DRAFT = EnumSet.of(Code.EMPTY, Code.INVALID_CONFIG, Code.INVALID_REFERENCE);

    private final WorkflowRepository workflows;
    private final WorkflowVersionRepository versions;
    private final AuditService audit;
    private final JdbcClient jdbc;

    WorkflowService(WorkflowRepository workflows, WorkflowVersionRepository versions, AuditService audit, JdbcClient jdbc) {
        this.workflows = workflows;
        this.versions = versions;
        this.audit = audit;
        this.jdbc = jdbc;
    }

    @PreAuthorize("hasRole('VIEWER')")
    @Transactional(readOnly = true)
    List<WorkflowSummary> list(CurrentUser user) {
        return jdbc.sql("""
                SELECT w.id, w.name, w.description, w.status, latest.version_number AS latest_version, active.version_number AS active_version,
                       (SELECT count(*) FROM workflow_nodes n WHERE n.version_id = latest.id) AS node_count,
                       run.status AS last_run_status, run.started_at AS last_run_at, w.updated_at
                FROM workflows w
                JOIN LATERAL (SELECT id, version_number FROM workflow_versions v WHERE v.workflow_id = w.id ORDER BY version_number DESC LIMIT 1) latest ON true
                LEFT JOIN workflow_versions active ON active.id = w.active_version_id
                LEFT JOIN LATERAL (SELECT status, started_at FROM workflow_runs r WHERE r.workflow_id = w.id ORDER BY started_at DESC LIMIT 1) run ON true
                WHERE w.organization_id = ? ORDER BY w.updated_at DESC""").param(user.organizationId()).query(WorkflowSummary.class).list();
    }

    /** @param versionNumber null for the latest version */
    @PreAuthorize("hasRole('VIEWER')")
    @Transactional(readOnly = true)
    WorkflowView get(CurrentUser user, UUID id, Integer versionNumber) {
        Workflow workflow = find(user, id);
        return view(workflow, versionNumber == null ? latest(id)
                : versions.findByWorkflowIdAndVersionNumber(id, versionNumber).orElseThrow(() -> ApiException.notFound("Version")));
    }

    @PreAuthorize("hasRole('VIEWER')")
    @Transactional(readOnly = true)
    List<VersionView> versions(CurrentUser user, UUID id) {
        Workflow workflow = find(user, id);
        return versions.findByWorkflowIdOrderByVersionNumberDesc(id).stream()
                .map(v -> new VersionView(v.versionNumber, v.status, v.createdAt, v.publishedAt, v.id.equals(workflow.activeVersionId))).toList();
    }

    @PreAuthorize("hasRole('VIEWER')")
    ValidationResult validate(GraphDto graph) {
        List<Problem> problems = GraphValidator.validate(graph.toGraph());
        return new ValidationResult(problems.isEmpty(), problems);
    }

    @PreAuthorize("hasRole('DEVELOPER')")
    WorkflowView create(CurrentUser user, WorkflowRequest request) {
        checkDraft(user, request.graph());
        Workflow workflow = new Workflow(user.organizationId(), user.userId());
        workflow.name = request.name();
        workflow.description = request.description();
        workflow = workflows.saveAndFlush(workflow);
        WorkflowVersion version = saveGraph(new WorkflowVersion(workflow.id, 1), request.graph());
        audit.record(user, "WORKFLOW_CREATED", "workflow", workflow.id, Map.of("name", workflow.name));
        return view(workflow, version);
    }

    /** Edits the current draft, or starts the next version if the latest one has been published. */
    @PreAuthorize("hasRole('DEVELOPER')")
    WorkflowView update(CurrentUser user, UUID id, WorkflowRequest request) {
        Workflow workflow = find(user, id);
        if (request.revision() == null) {
            throw ApiException.invalid("revision is required");
        }
        if (request.revision() != workflow.revision) {
            throw new OptimisticLockingFailureException("Workflow was edited concurrently");
        }
        checkDraft(user, request.graph());
        workflow.name = request.name();
        workflow.description = request.description();
        workflow.updatedAt = Instant.now();
        workflows.saveAndFlush(workflow);
        WorkflowVersion version = latest(id);
        if (version.status == WorkflowVersion.Status.PUBLISHED) {
            version = new WorkflowVersion(id, version.versionNumber + 1);
        }
        version = saveGraph(version, request.graph());
        audit.record(user, "WORKFLOW_UPDATED", "workflow", id, Map.of("version", version.versionNumber));
        return view(workflow, version);
    }

    /** Publishes the latest version, after which it can never change, and makes it the one new runs use. */
    @PreAuthorize("hasRole('DEVELOPER')")
    WorkflowView activate(CurrentUser user, UUID id) {
        Workflow workflow = find(user, id);
        WorkflowVersion version = latest(id);
        List<Problem> problems = GraphValidator.validate(version.toGraph());
        if (!problems.isEmpty()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "Fix the workflow before activating it", Map.of("problems", problems));
        }
        if (version.status == WorkflowVersion.Status.DRAFT) {
            version.publish();
        }
        workflow.activate(version.id);
        workflows.saveAndFlush(workflow);
        audit.record(user, "WORKFLOW_ACTIVATED", "workflow", id, Map.of("version", version.versionNumber));
        return view(workflow, version);
    }

    @PreAuthorize("hasRole('DEVELOPER')")
    WorkflowView pause(CurrentUser user, UUID id) {
        return change(user, id, "WORKFLOW_PAUSED", Workflow::pause);
    }

    @PreAuthorize("hasRole('DEVELOPER')")
    WorkflowView resume(CurrentUser user, UUID id) {
        return change(user, id, "WORKFLOW_RESUMED", Workflow::resume);
    }

    @PreAuthorize("hasRole('DEVELOPER')")
    WorkflowView deactivate(CurrentUser user, UUID id) {
        return change(user, id, "WORKFLOW_DEACTIVATED", Workflow::deactivate);
    }

    private WorkflowView change(CurrentUser user, UUID id, String action, Consumer<Workflow> transition) {
        Workflow workflow = find(user, id);
        transition.accept(workflow);
        workflows.saveAndFlush(workflow);
        audit.record(user, action, "workflow", id, Map.of());
        return view(workflow, latest(id));
    }

    Workflow find(CurrentUser user, UUID id) {
        return workflows.findByIdAndOrganizationId(id, user.organizationId()).orElseThrow(() -> ApiException.notFound("Workflow"));
    }

    private WorkflowVersion latest(UUID workflowId) {
        return versions.findFirstByWorkflowIdOrderByVersionNumberDesc(workflowId).orElseThrow();
    }

    private void checkDraft(CurrentUser user, GraphDto graph) {
        List<Problem> problems = GraphValidator.validate(graph.toGraph()).stream().filter(p -> !TOLERATED_IN_DRAFT.contains(p.code())).toList();
        if (!problems.isEmpty()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "The workflow structure is invalid", Map.of("problems", problems));
        }
        requireOwned(user, graph, NodeDto::queueId, "SELECT count(*) FROM queues WHERE organization_id = :org AND id IN (:ids)", "queue");
        requireOwned(user, graph, NodeDto::retryPolicyId,
                "SELECT count(*) FROM retry_policies WHERE organization_id = :org AND id IN (:ids)", "retry policy");
    }

    /** Foreign keys prove existence, not ownership, so references must be checked against the caller's organization. */
    private void requireOwned(CurrentUser user, GraphDto graph, Function<NodeDto, UUID> reference, String countSql, String what) {
        List<UUID> ids = graph.nodes().stream().map(reference).filter(Objects::nonNull).distinct().toList();
        if (!ids.isEmpty() && jdbc.sql(countSql).param("org", user.organizationId()).param("ids", ids).query(Integer.class).single() != ids.size()) {
            throw ApiException.invalid("A node refers to an unknown " + what);
        }
    }

    /**
     * Replaces nodes and edges. Flushes between the steps, because edges refer to nodes by key and Hibernate would
     * otherwise choose an order that violates those constraints.
     */
    private WorkflowVersion saveGraph(WorkflowVersion unsaved, GraphDto graph) {
        WorkflowVersion version = versions.saveAndFlush(unsaved);
        version.edges.clear();
        versions.flush();
        version.nodes.clear();
        versions.flush();
        graph.nodes().forEach(dto -> {
            WorkflowNode node = new WorkflowNode();
            node.version = version;
            node.nodeKey = dto.key();
            node.name = dto.name();
            node.type = dto.type();
            node.taskType = dto.taskType();
            node.config = dto.config();
            node.priority = dto.priority();
            node.timeoutMs = dto.timeoutMs();
            node.queueId = dto.queueId();
            node.retryPolicyId = dto.retryPolicyId();
            node.positionX = dto.x();
            node.positionY = dto.y();
            version.nodes.add(node);
        });
        versions.flush();
        graph.edges().forEach(dto -> {
            WorkflowEdge edge = new WorkflowEdge();
            edge.version = version;
            edge.sourceKey = dto.source();
            edge.targetKey = dto.target();
            edge.branch = dto.branch();
            version.edges.add(edge);
        });
        versions.flush();
        return version;
    }

    private WorkflowView view(Workflow w, WorkflowVersion v) {
        Integer active = w.activeVersionId == null ? null : v.id.equals(w.activeVersionId) ? Integer.valueOf(v.versionNumber)
                : versions.findById(w.activeVersionId).map(a -> a.versionNumber).orElse(null);
        return new WorkflowView(w.id, w.name, w.description, w.status, w.revision, v.versionNumber, v.status, active, GraphDto.of(v),
                GraphValidator.validate(v.toGraph()), w.updatedAt);
    }
}
