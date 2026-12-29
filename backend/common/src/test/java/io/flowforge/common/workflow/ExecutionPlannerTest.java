package io.flowforge.common.workflow;

import static io.flowforge.common.domain.JobStatus.*;
import static io.flowforge.common.workflow.Graphs.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.flowforge.common.workflow.ExecutionPlanner.Outcome;
import io.flowforge.common.workflow.WorkflowGraph.Node;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ExecutionPlannerTest {

    private static final Outcome OK = new Outcome(SUCCEEDED, null);
    private static final Outcome TRUE = new Outcome(SUCCEEDED, true);
    private static final Outcome ACTIVE = new Outcome(RUNNING, null);
    private static final Outcome DEAD = new Outcome(DEAD_LETTERED, null);

    private final WorkflowGraph diamond = graph(List.of(task("a"), task("b"), task("c"), task("d")), "a>b", "a>c", "b>d", "c>d");
    // c chooses between yes and no; both lead to join; no has a further step behind it
    private final WorkflowGraph branching = graph(List.of(node("c", NodeType.CONDITION, "{}"), task("yes"), task("no"), task("afterNo"),
            task("join")), "c>yes:true", "c>no:false", "no>afterNo", "yes>join", "afterNo>join");

    private static List<String> eligible(WorkflowGraph graph, Map<String, Outcome> outcomes) {
        return ExecutionPlanner.plan(graph, outcomes).eligible().stream().map(Node::key).toList();
    }

    @Test
    void startsRootsThenParallelBranchesThenJoin() {
        assertThat(eligible(diamond, Map.of())).containsExactly("a");
        assertThat(eligible(diamond, Map.of("a", ACTIVE))).isEmpty();
        assertThat(eligible(diamond, Map.of("a", OK))).containsExactly("b", "c");
        assertThat(eligible(diamond, Map.of("a", OK, "b", OK, "c", ACTIVE))).as("join waits for both").isEmpty();
        assertThat(eligible(diamond, Map.of("a", OK, "b", OK, "c", OK))).containsExactly("d");
    }

    @Test
    void finishesOnlyWhenEverythingIsDone() {
        assertThat(ExecutionPlanner.plan(diamond, Map.of("a", OK, "b", OK, "c", OK, "d", ACTIVE)).finalStatus()).isNull();
        assertThat(ExecutionPlanner.plan(diamond, Map.of("a", OK, "b", OK, "c", OK, "d", OK)).finalStatus()).isEqualTo(RunStatus.SUCCEEDED);
    }

    @Test
    void failureBlocksDownstreamButLetsOtherBranchesFinish() {
        var running = ExecutionPlanner.plan(diamond, Map.of("a", OK, "b", DEAD, "c", ACTIVE));
        assertThat(running.eligible()).isEmpty();
        assertThat(running.finalStatus()).isNull();
        assertThat(ExecutionPlanner.plan(diamond, Map.of("a", OK, "b", DEAD, "c", OK)).finalStatus()).isEqualTo(RunStatus.FAILED);
    }

    @Test
    void skipsTheWholeBranchNotTakenAndStillReachesTheJoin() {
        var plan = ExecutionPlanner.plan(branching, Map.of("c", TRUE));
        assertThat(plan.eligible()).extracting(Node::key).containsExactly("yes");
        assertThat(plan.skipped()).containsExactlyInAnyOrder("no", "afterNo");
        assertThat(eligible(branching, Map.of("c", TRUE, "yes", OK))).containsExactly("join");
        assertThat(ExecutionPlanner.plan(branching, Map.of("c", TRUE, "yes", OK, "join", OK)).finalStatus()).isEqualTo(RunStatus.SUCCEEDED);
    }

    @Test
    void cancelledNodeCancelsTheRun() {
        var single = graph(List.of(task("a"), task("b")), "a>b");
        assertThat(ExecutionPlanner.plan(single, Map.of("a", new Outcome(CANCELLED, null))).finalStatus()).isEqualTo(RunStatus.CANCELLED);
    }
}
