package io.pointsman.common.workflow;

import static io.pointsman.common.workflow.Graphs.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.pointsman.common.job.ExecutionStore;
import io.pointsman.common.job.JobStore;
import io.pointsman.common.workflow.RunEngine.StartRequest;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import testapp.PostgresTest;

class RunEngineIT extends PostgresTest {

    @Autowired
    private RunEngine engine;
    @Autowired
    private JobStore jobs;
    @Autowired
    private ExecutionStore executions;

    private UUID workflow(UUID org, WorkflowGraph graph) {
        UUID workflow = UUID.randomUUID();
        UUID version = UUID.randomUUID();
        jdbc.sql("INSERT INTO workflows (id, organization_id, name, status) VALUES (?, ?, 'wf', 'DRAFT')").params(workflow, org).update();
        jdbc.sql("INSERT INTO workflow_versions (id, workflow_id, version_number, status) VALUES (?, ?, 1, 'DRAFT')").params(version, workflow).update();
        graph.nodes().forEach(n -> jdbc.sql("""
                INSERT INTO workflow_nodes (id, version_id, node_key, name, type, task_type, config) VALUES (?, ?, ?, ?, ?, ?, CAST(? AS jsonb))""")
                .params(UUID.randomUUID(), version, n.key(), n.name(), n.type().name(), n.taskType(), n.config().toString()).update());
        graph.edges().forEach(e -> jdbc.sql("INSERT INTO workflow_edges (id, version_id, source_key, target_key, branch) VALUES (?, ?, ?, ?, ?)")
                .params(UUID.randomUUID(), version, e.source(), e.target(), e.branch()).update());
        jdbc.sql("UPDATE workflow_versions SET status = 'PUBLISHED' WHERE id = ?").param(version).update();
        jdbc.sql("UPDATE workflows SET status = 'ACTIVE', active_version_id = ? WHERE id = ?").params(version, workflow).update();
        return workflow;
    }

    private UUID start(UUID org, UUID workflow, String input) {
        return engine.start(new StartRequest(org, workflow, json(input), "MANUAL", null, "corr", null)).runId();
    }

    private UUID jobOf(UUID run, String key) {
        return jdbc.sql("SELECT id FROM jobs WHERE run_id = ? AND node_key = ?").params(run, key).query(UUID.class).single();
    }

    private List<String> started(UUID run) {
        return jdbc.sql("SELECT node_key FROM jobs WHERE run_id = ? ORDER BY node_key").param(run).query(String.class).list();
    }

    private void complete(UUID run, String key, String result) {
        UUID job = jobOf(run, key);
        var claim = executions.claim(job, queue(job), worker(1, "echo"), Duration.ofMinutes(1), Duration.ofMinutes(1)).orElseThrow();
        executions.succeed(claim.executionId(), json(result));
        engine.advance(run);
    }

    private String runStatus(UUID run) {
        return jdbc.sql("SELECT status FROM workflow_runs WHERE id = ?").param(run).query(String.class).single();
    }

    @Test
    void conditionReadsUpstreamOutputAndRoutesTheRun() {
        UUID org = organization();
        var graph = graphWithCondition();
        UUID run = start(org, workflow(org, graph), "{}");
        assertThat(started(run)).containsExactly("a");
        complete(run, "a", "{\"score\":7}");
        assertThat(started(run)).as("condition evaluated inline, low branch skipped").containsExactly("a", "check", "high");
        assertThat(jdbc.sql("SELECT payload->'upstream'->'check'->>'branch' FROM jobs WHERE id = ?").param(jobOf(run, "high"))
                .query(String.class).single()).isEqualTo("true");
        complete(run, "high", "{}");
        assertThat(runStatus(run)).isEqualTo("SUCCEEDED");
    }

    private static WorkflowGraph graphWithCondition() {
        return Graphs.graph(List.of(Graphs.task("a"),
                Graphs.node("check", NodeType.CONDITION, "{\"source\":\"nodes.a.score\",\"operator\":\"GT\",\"value\":5}"),
                Graphs.task("high"), Graphs.task("low")), "a>check", "check>high:true", "check>low:false");
    }

    @Test
    void conditionThatCannotBeEvaluatedFailsTheRun() {
        UUID org = organization();
        UUID run = start(org, workflow(org, graphWithCondition()), "{}");
        complete(run, "a", "{\"score\":\"many\"}");
        assertThat(runStatus(run)).isEqualTo("FAILED");
        assertThat(status(jobOf(run, "check"))).isEqualTo("FAILED");
        assertThat(jobs.replay(jobOf(run, "check"))).as("same data, same error").isFalse();
    }

    @Test
    void concurrentAdvancesStartEachNodeOnce() throws Exception {
        UUID org = organization();
        UUID run = start(org, workflow(org, Graphs.graph(List.of(Graphs.task("a"), Graphs.task("b"), Graphs.task("c")), "a>b", "a>c")), "{}");
        UUID job = jobOf(run, "a");
        var claim = executions.claim(job, queue(job), worker(1, "echo"), Duration.ofMinutes(1), Duration.ofMinutes(1)).orElseThrow();
        executions.succeed(claim.executionId(), json("{}"));
        try (var pool = Executors.newFixedThreadPool(6)) {
            Callable<Void> advance = () -> {
                engine.advance(run);
                return null;
            };
            for (var f : pool.invokeAll(java.util.Collections.nCopies(6, advance))) {
                f.get();
            }
        }
        assertThat(started(run)).containsExactly("a", "b", "c");
    }

    @Test
    void repeatedIdempotencyKeyReturnsTheSameRun() {
        UUID org = organization();
        UUID workflow = workflow(org, Graphs.graph(List.of(Graphs.task("a"))));
        var request = new StartRequest(org, workflow, json("{}"), "MANUAL", "k1", "corr", null);
        var first = engine.start(request);
        assertThat(engine.start(request)).isEqualTo(new RunEngine.Started(first.runId(), false));
    }

    @Test
    void cancellingARunCancelsItsWaitingJobs() {
        UUID org = organization();
        UUID run = start(org, workflow(org, Graphs.graph(List.of(Graphs.task("a"), Graphs.task("b")))), "{}");
        assertThat(engine.cancel(run)).isTrue();
        assertThat(status(jobOf(run, "a"))).isEqualTo("CANCELLED");
        assertThat(status(jobOf(run, "b"))).isEqualTo("CANCELLED");
        assertThat(engine.cancel(run)).isFalse();
    }

    @Test
    void replayingAFailedJobReopensTheRun() {
        UUID org = organization();
        UUID run = start(org, workflow(org, Graphs.graph(List.of(Graphs.task("a"), Graphs.task("b")), "a>b")), "{}");
        UUID job = jobOf(run, "a");
        var claim = executions.claim(job, queue(job), worker(1, "echo"), Duration.ofMinutes(1), Duration.ofMinutes(1)).orElseThrow();
        executions.fail(claim.executionId(), new ExecutionStore.Failure(io.pointsman.common.domain.JobStatus.FAILED, "X", "x", false));
        engine.advance(run);
        assertThat(runStatus(run)).isEqualTo("FAILED");
        assertThat(jobs.replay(job)).isTrue();
        assertThat(runStatus(run)).isEqualTo("RUNNING");
        complete(run, "a", "{}");
        complete(run, "b", "{}");
        assertThat(runStatus(run)).isEqualTo("SUCCEEDED");
    }

    @Test
    void foreignWorkflowsCannotBeStartedAndPublishedVersionsCannotChange() {
        UUID org = organization();
        UUID workflow = workflow(org, Graphs.graph(List.of(Graphs.task("a"))));
        assertThatThrownBy(() -> start(organization(), workflow, "{}")).isInstanceOf(RunEngine.NotRunnableException.class);
        assertThatThrownBy(() -> jdbc.sql("""
                UPDATE workflow_nodes SET name = 'x' WHERE version_id = (SELECT active_version_id FROM workflows WHERE id = ?)""")
                .param(workflow).update()).isInstanceOf(DataAccessException.class).hasMessageContaining("immutable");
    }
}
