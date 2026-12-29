package io.pointsman.common.workflow;

import com.fasterxml.jackson.databind.JsonNode;
import io.pointsman.common.domain.Priority;
import java.util.List;
import java.util.UUID;

/** A workflow definition as a plain value, independent of how it is stored. */
public record WorkflowGraph(List<Node> nodes, List<Edge> edges) {

    public record Node(String key, String name, NodeType type, String taskType, JsonNode config, Priority priority,
                       long timeoutMs, UUID queueId, UUID retryPolicyId) {
    }

    /** {@code branch} is set exactly on edges that leave a CONDITION node. */
    public record Edge(String source, String target, Boolean branch) {
    }

    public List<Edge> incoming(String key) {
        return edges.stream().filter(e -> e.target().equals(key)).toList();
    }
}
