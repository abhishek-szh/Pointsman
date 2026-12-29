package io.flowforge.common.workflow;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.flowforge.common.domain.Priority;
import io.flowforge.common.workflow.WorkflowGraph.Edge;
import io.flowforge.common.workflow.WorkflowGraph.Node;
import java.util.Arrays;
import java.util.List;

/** Compact graph notation for tests: edges are written "a>b", "cond>b:true". */
public final class Graphs {

    private Graphs() {
    }

    public static Node task(String key) {
        return node(key, NodeType.TASK, "{}");
    }

    public static Node node(String key, NodeType type, String config) {
        return new Node(key, key, type, type == NodeType.TASK ? "echo" : null, json(config), Priority.NORMAL, 1000, null, null);
    }

    public static WorkflowGraph graph(List<Node> nodes, String... edges) {
        return new WorkflowGraph(nodes, Arrays.stream(edges).map(e -> {
            String[] parts = e.split("[>:]");
            return new Edge(parts[0], parts[1], parts.length == 3 ? Boolean.valueOf(parts[2]) : null);
        }).toList());
    }

    public static JsonNode json(String text) {
        try {
            return new ObjectMapper().readTree(text);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException(e);
        }
    }
}
