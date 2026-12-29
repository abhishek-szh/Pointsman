package io.pointsman.common.workflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.pointsman.common.domain.JobStatus;
import io.pointsman.common.domain.Priority;
import io.pointsman.common.job.JobStore;
import io.pointsman.common.job.NewJob;
import io.pointsman.common.support.Json;
import io.pointsman.common.workflow.ExecutionPlanner.Outcome;
import io.pointsman.common.workflow.ExecutionPlanner.Plan;
import io.pointsman.common.workflow.WorkflowGraph.Edge;
import io.pointsman.common.workflow.WorkflowGraph.Node;
import java.sql.Types;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Starts workflow runs and moves them forward. {@link #advance} recomputes everything from the database while holding
 * the run's row lock, so it may be called any number of times, by any instance, in any order.
 */
@Component
@Transactional
public class RunEngine {

    public record StartRequest(UUID organizationId, UUID workflowId, JsonNode input, String trigger, String idempotencyKey,
                               String correlationId, String traceParent) {
    }

    /** @param created false if the idempotency key had been used before and {@code runId} is the earlier run */
    public record Started(UUID runId, boolean created) {
    }

    /** The workflow has no active version, or is paused. */
    public static class NotRunnableException extends RuntimeException {
        public NotRunnableException(String message) {
            super(message);
        }
    }

    private record Run(UUID id, UUID organizationId, UUID versionId, JsonNode input, String correlationId, String traceParent) {
    }

    private final JdbcClient jdbc;
    private final JobStore jobs;
    private final Json json;

    public RunEngine(JdbcClient jdbc, JobStore jobs, Json json) {
        this.jdbc = jdbc;
        this.jobs = jobs;
        this.json = json;
    }

    @Transactional(noRollbackFor = NotRunnableException.class)
    public Started start(StartRequest request) {
        UUID id = UUID.randomUUID();
        // FOR SHARE: a concurrent pause or deactivation is either seen here or waits until the run exists.
        UUID version = jdbc.sql("SELECT active_version_id FROM workflows WHERE id = ? AND organization_id = ? AND status = 'ACTIVE' FOR SHARE")
                .params(request.workflowId(), request.organizationId()).query(UUID.class).optional()
                .orElseThrow(() -> new NotRunnableException("Workflow is not active"));
        int inserted = jdbc.sql("""
                INSERT INTO workflow_runs (id, organization_id, workflow_id, version_id, status, trigger_type, input,
                                           idempotency_key, correlation_id, trace_parent)
                VALUES (:id, :org, :workflow, :version, 'RUNNING', :trigger, CAST(:input AS jsonb), :key, :correlationId, :trace)
                ON CONFLICT DO NOTHING""")
                .param("id", id).param("org", request.organizationId()).param("workflow", request.workflowId()).param("version", version)
                .param("trigger", request.trigger()).param("input", json.write(request.input()))
                .param("key", request.idempotencyKey(), Types.VARCHAR).param("correlationId", request.correlationId())
                .param("trace", request.traceParent(), Types.VARCHAR).update();
        if (inserted == 0) {
            return new Started(jdbc.sql("SELECT id FROM workflow_runs WHERE organization_id = ? AND idempotency_key = ?")
                    .params(request.organizationId(), request.idempotencyKey()).query(UUID.class).single(), false);
        }
        advance(id);
        return new Started(id, true);
    }

    /** Starts every node whose dependencies are met and closes the run once nothing is left to do. */
    public void advance(UUID runId) {
        Optional<Run> locked = jdbc.sql("SELECT * FROM workflow_runs WHERE id = ? AND status = 'RUNNING' FOR NO KEY UPDATE").param(runId)
                .query((rs, n) -> new Run(runId, rs.getObject("organization_id", UUID.class), rs.getObject("version_id", UUID.class),
                        json.tree(rs.getString("input")), rs.getString("correlation_id"), rs.getString("trace_parent")))
                .optional();
        if (locked.isEmpty()) {
            return;
        }
        Run run = locked.get();
        WorkflowGraph graph = loadGraph(run.versionId());
        Map<String, Outcome> outcomes = new HashMap<>();
        ObjectNode results = JsonNodeFactory.instance.objectNode();
        jdbc.sql("SELECT node_key, kind, status, result FROM jobs WHERE run_id = ?").param(runId).query(rs -> {
            JsonNode result = json.tree(rs.getString("result"));
            results.set(rs.getString("node_key"), result);
            Boolean branch = rs.getString("kind").equals("CONDITION") ? result.path("branch").asBoolean() : null;
            outcomes.put(rs.getString("node_key"), new Outcome(JobStatus.valueOf(rs.getString("status")), branch));
        });

        Plan plan = ExecutionPlanner.plan(graph, outcomes);
        while (!plan.eligible().isEmpty()) {
            for (Node node : plan.eligible()) {
                outcomes.put(node.key(), startNode(run, graph, node, results));
            }
            plan = ExecutionPlanner.plan(graph, outcomes); // conditions finish at once and may unlock more
        }
        if (plan.finalStatus() == null) {
            jdbc.sql("UPDATE workflow_runs SET updated_at = now() WHERE id = ?").param(runId).update();
        } else {
            jdbc.sql("UPDATE workflow_runs SET status = ?, updated_at = now(), finished_at = now() WHERE id = ?")
                    .params(plan.finalStatus().name(), runId).update();
        }
    }

    /** Finishes a DELAY node whose time has come. Locks the run first, like every other operation on both. */
    public void completeDelay(UUID runId, UUID jobId) {
        jdbc.sql("SELECT id FROM workflow_runs WHERE id = ? FOR NO KEY UPDATE").param(runId).query(UUID.class).single();
        if (jobs.completeControlNode(jobId, JsonNodeFactory.instance.objectNode())) {
            advance(runId);
        }
    }

    private Outcome startNode(Run run, WorkflowGraph graph, Node node, ObjectNode results) {
        ObjectNode payload = JsonNodeFactory.instance.objectNode();
        payload.set("config", node.config());
        payload.set("input", run.input());
        ObjectNode upstream = payload.putObject("upstream");
        for (Edge edge : graph.incoming(node.key())) {
            if (results.has(edge.source())) {
                upstream.set(edge.source(), results.get(edge.source()));
            }
        }
        Duration delay = node.type() == NodeType.DELAY ? Duration.ofSeconds(node.config().path("delaySeconds").asLong()) : null;
        UUID jobId = jobs.submit(new NewJob(run.organizationId(), run.id(), node.key(), node.type(), node.name(), node.taskType(),
                node.queueId(), node.retryPolicyId(), node.priority(), payload, node.timeoutMs(), null, delay, null,
                run.correlationId(), run.traceParent())).jobId();
        return node.type() == NodeType.CONDITION ? evaluateCondition(run, node, jobId, results) : new Outcome(JobStatus.PENDING, null);
    }

    private Outcome evaluateCondition(Run run, Node node, UUID jobId, ObjectNode results) {
        ObjectNode context = JsonNodeFactory.instance.objectNode();
        context.set("input", run.input());
        context.set("nodes", results);
        try {
            boolean branch = Condition.parse(node.config()).evaluate(context);
            JsonNode result = JsonNodeFactory.instance.objectNode().put("branch", branch);
            jobs.completeControlNode(jobId, result);
            results.set(node.key(), result);
            return new Outcome(JobStatus.SUCCEEDED, branch);
        } catch (IllegalArgumentException e) {
            // Data the definition did not expect, e.g. comparing text with a number. Retrying cannot help.
            jobs.failControlNode(jobId, e.getMessage());
            return new Outcome(JobStatus.FAILED, null);
        }
    }

    public WorkflowGraph loadGraph(UUID versionId) {
        List<Node> nodes = jdbc.sql("SELECT * FROM workflow_nodes WHERE version_id = ? ORDER BY node_key").param(versionId)
                .query((rs, n) -> new Node(rs.getString("node_key"), rs.getString("name"), NodeType.valueOf(rs.getString("type")),
                        rs.getString("task_type"), json.tree(rs.getString("config")), Priority.valueOf(rs.getString("priority")),
                        rs.getLong("timeout_ms"), rs.getObject("queue_id", UUID.class), rs.getObject("retry_policy_id", UUID.class)))
                .list();
        List<Edge> edges = jdbc.sql("SELECT source_key, target_key, branch FROM workflow_edges WHERE version_id = ?").param(versionId)
                .query((rs, n) -> new Edge(rs.getString(1), rs.getString(2), (Boolean) rs.getObject(3))).list();
        return new WorkflowGraph(nodes, edges);
    }

    /**
     * Cancels a run and everything in it that has not finished.
     *
     * @return false if the run had already ended
     */
    public boolean cancel(UUID runId) {
        boolean cancelled = jdbc.sql("""
                UPDATE workflow_runs SET status = 'CANCELLED', finished_at = now(), updated_at = now()
                WHERE id = ? AND status = 'RUNNING'""").param(runId).update() == 1;
        if (cancelled) {
            jdbc.sql("SELECT id FROM jobs WHERE run_id = ? ORDER BY id").param(runId).query(UUID.class).list().forEach(jobs::cancel);
        }
        return cancelled;
    }
}
