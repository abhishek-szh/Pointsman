package io.pointsman.controlplane.workflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import io.pointsman.common.domain.Priority;
import io.pointsman.common.workflow.GraphValidator.Problem;
import io.pointsman.common.workflow.NodeType;
import io.pointsman.common.workflow.WorkflowGraph;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

final class WorkflowDtos {

    private WorkflowDtos() {
    }

    record NodeDto(@NotNull @Pattern(regexp = "[A-Za-z0-9_-]{1,60}", message = "may contain letters, digits, _ and -") String key,
                   @NotBlank @Size(max = 120) String name, @NotNull NodeType type, @Size(max = 80) String taskType, JsonNode config,
                   Priority priority, @Min(100) @Max(86_400_000) Long timeoutMs, UUID queueId, UUID retryPolicyId, double x, double y) {

        NodeDto {
            config = config == null || config.isNull() ? JsonNodeFactory.instance.objectNode() : config;
            priority = priority == null ? Priority.NORMAL : priority;
            timeoutMs = timeoutMs == null ? Long.valueOf(60_000) : timeoutMs;
            taskType = type == NodeType.TASK && taskType == null ? "" : taskType;
        }
    }

    record EdgeDto(@NotBlank String source, @NotBlank String target, Boolean branch) {
    }

    record GraphDto(@NotNull @Size(max = 200) List<@Valid NodeDto> nodes, @NotNull @Size(max = 1000) List<@Valid EdgeDto> edges) {

        WorkflowGraph toGraph() {
            return new WorkflowGraph(
                    nodes.stream().map(n -> new WorkflowGraph.Node(n.key, n.name, n.type, n.taskType, n.config, n.priority, n.timeoutMs,
                            n.queueId, n.retryPolicyId)).toList(),
                    edges.stream().map(e -> new WorkflowGraph.Edge(e.source, e.target, e.branch)).toList());
        }

        static GraphDto of(WorkflowVersion version) {
            return new GraphDto(
                    version.nodes.stream().map(n -> new NodeDto(n.nodeKey, n.name, n.type, n.taskType, n.config, n.priority, n.timeoutMs,
                            n.queueId, n.retryPolicyId, n.positionX, n.positionY)).toList(),
                    version.edges.stream().map(e -> new EdgeDto(e.sourceKey, e.targetKey, e.branch)).toList());
        }
    }

    /** @param revision the revision the edit is based on; required for updates, ignored on creation */
    record WorkflowRequest(@NotBlank @Size(max = 120) String name, @Size(max = 1000) String description, @NotNull @Valid GraphDto graph,
                           Long revision) {
    }

    record WorkflowView(UUID id, String name, String description, Workflow.Status status, long revision, int version,
                        WorkflowVersion.Status versionStatus, Integer activeVersion, GraphDto graph, List<Problem> problems, Instant updatedAt) {
    }

    record WorkflowSummary(UUID id, String name, String description, String status, int latestVersion, Integer activeVersion, int nodeCount,
                           String lastRunStatus, Instant lastRunAt, Instant updatedAt) {
    }

    record VersionView(int version, WorkflowVersion.Status status, Instant createdAt, Instant publishedAt, boolean active) {
    }

    record ValidationResult(boolean valid, List<Problem> problems) {
    }

    record RunRequest(JsonNode input) {
    }

    record RunSummary(UUID id, UUID workflowId, String workflowName, int version, String status, String triggerType, Instant startedAt,
                      Instant finishedAt) {
    }

    record RunJob(UUID id, String nodeKey, String status, int attempt, String errorMessage, Instant startedAt, Instant finishedAt) {
    }

    record RunView(RunSummary run, JsonNode input, String correlationId, GraphDto graph, List<RunJob> jobs) {
    }
}
