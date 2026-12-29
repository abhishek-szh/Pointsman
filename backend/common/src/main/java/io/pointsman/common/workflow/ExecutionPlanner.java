package io.pointsman.common.workflow;

import io.pointsman.common.domain.JobStatus;
import io.pointsman.common.workflow.WorkflowGraph.Edge;
import io.pointsman.common.workflow.WorkflowGraph.Node;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pure function from "what has happened so far" to "what may start now".
 *
 * <p>An edge is <em>taken</em> when its source succeeded and, for conditions, the branch matches. It is <em>dead</em>
 * when the source was skipped or the other branch was chosen. A node becomes eligible once every incoming edge is
 * decided and at least one is taken; it is skipped when all are dead. A failed source leaves its edges undecided, so
 * nothing downstream starts, while independent branches still run to completion.
 */
public final class ExecutionPlanner {

    /** @param branch result of a CONDITION node, otherwise null */
    public record Outcome(JobStatus status, Boolean branch) {
    }

    /** @param finalStatus set once nothing is running and nothing more can start */
    public record Plan(List<Node> eligible, Set<String> skipped, RunStatus finalStatus) {
    }

    private enum EdgeState { TAKEN, DEAD, UNDECIDED }

    private ExecutionPlanner() {
    }

    public static Plan plan(WorkflowGraph graph, Map<String, Outcome> outcomes) {
        Set<String> skipped = findSkipped(graph, outcomes);
        List<Node> eligible = new ArrayList<>();
        for (Node node : graph.nodes()) {
            if (outcomes.containsKey(node.key()) || skipped.contains(node.key())) {
                continue;
            }
            List<EdgeState> incoming = states(graph.incoming(node.key()), outcomes, skipped);
            if (!incoming.contains(EdgeState.UNDECIDED)) {
                eligible.add(node);
            }
        }
        return new Plan(eligible, skipped, eligible.isEmpty() ? finalStatus(outcomes) : null);
    }

    /** Skipping cascades, so iterate until nothing changes. */
    private static Set<String> findSkipped(WorkflowGraph graph, Map<String, Outcome> outcomes) {
        Set<String> skipped = new HashSet<>();
        boolean changed = true;
        while (changed) {
            changed = false;
            for (Node node : graph.nodes()) {
                List<Edge> incoming = graph.incoming(node.key());
                if (!incoming.isEmpty() && !outcomes.containsKey(node.key()) && !skipped.contains(node.key())
                        && states(incoming, outcomes, skipped).stream().allMatch(s -> s == EdgeState.DEAD)) {
                    changed = skipped.add(node.key());
                }
            }
        }
        return skipped;
    }

    private static List<EdgeState> states(List<Edge> edges, Map<String, Outcome> outcomes, Set<String> skipped) {
        return edges.stream().map(edge -> {
            if (skipped.contains(edge.source())) {
                return EdgeState.DEAD;
            }
            Outcome source = outcomes.get(edge.source());
            if (source == null || source.status() != JobStatus.SUCCEEDED) {
                return EdgeState.UNDECIDED;
            }
            return edge.branch() == null || edge.branch().equals(source.branch()) ? EdgeState.TAKEN : EdgeState.DEAD;
        }).toList();
    }

    private static RunStatus finalStatus(Map<String, Outcome> outcomes) {
        boolean failed = false;
        boolean cancelled = false;
        for (Outcome outcome : outcomes.values()) {
            if (!outcome.status().isTerminal()) {
                return null;
            }
            cancelled |= outcome.status() == JobStatus.CANCELLED;
            failed |= outcome.status() != JobStatus.CANCELLED && outcome.status() != JobStatus.SUCCEEDED;
        }
        if (failed) {
            return RunStatus.FAILED;
        }
        return cancelled ? RunStatus.CANCELLED : RunStatus.SUCCEEDED;
    }
}
