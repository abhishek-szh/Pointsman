package io.flowforge.common.workflow;

import io.flowforge.common.workflow.WorkflowGraph.Edge;
import io.flowforge.common.workflow.WorkflowGraph.Node;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Checks that a graph is an executable DAG. Reports every problem at once so the editor can show them together. */
public final class GraphValidator {

    public static final long MAX_DELAY_SECONDS = 30L * 24 * 3600;

    public enum Code { EMPTY, DUPLICATE_NODE, UNKNOWN_NODE, CYCLE, INVALID_CONFIG, INVALID_BRANCH, DUPLICATE_EDGE, INVALID_REFERENCE }

    public record Problem(Code code, String nodeKey, String message) {
    }

    private GraphValidator() {
    }

    public static List<Problem> validate(WorkflowGraph graph) {
        List<Problem> problems = new ArrayList<>();
        if (graph.nodes().isEmpty()) {
            problems.add(new Problem(Code.EMPTY, null, "A workflow needs at least one node"));
            return problems;
        }
        Map<String, Node> nodes = new HashMap<>();
        for (Node node : graph.nodes()) {
            if (nodes.putIfAbsent(node.key(), node) != null) {
                problems.add(new Problem(Code.DUPLICATE_NODE, node.key(), "Node key '%s' is used twice".formatted(node.key())));
            }
        }
        checkEdges(graph, nodes, problems);
        if (!problems.isEmpty()) {
            return problems; // the remaining checks need a well-formed graph
        }
        Set<String> cyclic = nodesOnOrBehindCycle(graph);
        if (!cyclic.isEmpty()) {
            problems.add(new Problem(Code.CYCLE, cyclic.stream().sorted().findFirst().orElseThrow(),
                    "Circular dependency involving: " + String.join(", ", cyclic.stream().sorted().toList())));
        }
        graph.nodes().forEach(node -> checkConfig(node, graph, nodes, problems));
        return problems;
    }

    private static void checkEdges(WorkflowGraph graph, Map<String, Node> nodes, List<Problem> problems) {
        Set<Edge> seen = new HashSet<>();
        for (Edge edge : graph.edges()) {
            boolean known = true;
            for (String key : List.of(edge.source(), edge.target())) {
                if (!nodes.containsKey(key)) {
                    known = false;
                    problems.add(new Problem(Code.UNKNOWN_NODE, null, "Connection refers to unknown node '%s'".formatted(key)));
                }
            }
            if (!seen.add(edge)) {
                problems.add(new Problem(Code.DUPLICATE_EDGE, edge.source(),
                        "Duplicate connection %s to %s".formatted(edge.source(), edge.target())));
            }
            if (edge.source().equals(edge.target())) {
                problems.add(new Problem(Code.CYCLE, edge.source(), "Node '%s' depends on itself".formatted(edge.source())));
            }
            if (known && (nodes.get(edge.source()).type() == NodeType.CONDITION) != (edge.branch() != null)) {
                problems.add(new Problem(Code.INVALID_BRANCH, edge.source(),
                        "Connections leaving a condition need a true/false branch; other connections must not have one"));
            }
        }
    }

    /** Kahn's algorithm: whatever cannot be sorted topologically sits on a cycle or behind one. */
    private static Set<String> nodesOnOrBehindCycle(WorkflowGraph graph) {
        Map<String, Integer> inDegree = new HashMap<>();
        Map<String, List<String>> targets = new HashMap<>();
        graph.nodes().forEach(n -> inDegree.put(n.key(), 0));
        for (Edge e : graph.edges()) {
            inDegree.merge(e.target(), 1, Integer::sum);
            targets.computeIfAbsent(e.source(), k -> new ArrayList<>()).add(e.target());
        }
        Deque<String> ready = new ArrayDeque<>();
        inDegree.forEach((key, degree) -> {
            if (degree == 0) {
                ready.add(key);
            }
        });
        Set<String> remaining = new HashSet<>(inDegree.keySet());
        while (!ready.isEmpty()) {
            String key = ready.poll();
            remaining.remove(key);
            for (String target : targets.getOrDefault(key, List.of())) {
                if (inDegree.merge(target, -1, Integer::sum) == 0) {
                    ready.add(target);
                }
            }
        }
        return remaining;
    }

    private static void checkConfig(Node node, WorkflowGraph graph, Map<String, Node> nodes, List<Problem> problems) {
        switch (node.type()) {
            case TASK -> {
                if (node.taskType() == null || node.taskType().isBlank()) {
                    problems.add(new Problem(Code.INVALID_CONFIG, node.key(), "Choose a task type"));
                }
            }
            case DELAY -> {
                var seconds = node.config().path("delaySeconds");
                if (!seconds.isIntegralNumber() || seconds.asLong() < 1 || seconds.asLong() > MAX_DELAY_SECONDS) {
                    problems.add(new Problem(Code.INVALID_CONFIG, node.key(), "delaySeconds must be a whole number from 1 to " + MAX_DELAY_SECONDS));
                }
            }
            case CONDITION -> checkCondition(node, graph, nodes, problems);
        }
    }

    private static void checkCondition(Node node, WorkflowGraph graph, Map<String, Node> nodes, List<Problem> problems) {
        try {
            Condition.parse(node.config()).referencedNode().ifPresent(ref -> {
                if (!nodes.containsKey(ref) || !ancestors(graph, node.key()).contains(ref)) {
                    problems.add(new Problem(Code.INVALID_REFERENCE, node.key(),
                            "Condition reads node '%s', which does not run before it".formatted(ref)));
                }
            });
        } catch (IllegalArgumentException e) {
            problems.add(new Problem(Code.INVALID_CONFIG, node.key(), e.getMessage()));
        }
    }

    private static Set<String> ancestors(WorkflowGraph graph, String key) {
        Set<String> found = new HashSet<>();
        Deque<String> open = new ArrayDeque<>(List.of(key));
        while (!open.isEmpty()) {
            for (Edge e : graph.incoming(open.poll())) {
                if (found.add(e.source())) {
                    open.add(e.source());
                }
            }
        }
        return found;
    }
}
