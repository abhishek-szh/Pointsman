package io.pointsman.controlplane.workflow;

import io.pointsman.common.workflow.WorkflowGraph;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** A draft can be edited freely. Publishing freezes it for good, which a database trigger enforces as well. */
@Entity
@Table(name = "workflow_versions")
class WorkflowVersion {

    enum Status { DRAFT, PUBLISHED }

    @Id
    UUID id;
    UUID workflowId;
    int versionNumber;
    @Enumerated(EnumType.STRING)
    Status status;
    Instant createdAt;
    Instant publishedAt;
    @OneToMany(mappedBy = "version", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("nodeKey")
    List<WorkflowNode> nodes = new ArrayList<>();
    @OneToMany(mappedBy = "version", cascade = CascadeType.ALL, orphanRemoval = true)
    List<WorkflowEdge> edges = new ArrayList<>();

    protected WorkflowVersion() {
    }

    WorkflowVersion(UUID workflowId, int versionNumber) {
        this.id = UUID.randomUUID();
        this.workflowId = workflowId;
        this.versionNumber = versionNumber;
        this.status = Status.DRAFT;
        this.createdAt = Instant.now();
    }

    void publish() {
        status = Status.PUBLISHED;
        publishedAt = Instant.now();
    }

    WorkflowGraph toGraph() {
        return new WorkflowGraph(
                nodes.stream().map(n -> new WorkflowGraph.Node(n.nodeKey, n.name, n.type, n.taskType, n.config, n.priority, n.timeoutMs,
                        n.queueId, n.retryPolicyId)).toList(),
                edges.stream().map(e -> new WorkflowGraph.Edge(e.sourceKey, e.targetKey, e.branch)).toList());
    }
}
