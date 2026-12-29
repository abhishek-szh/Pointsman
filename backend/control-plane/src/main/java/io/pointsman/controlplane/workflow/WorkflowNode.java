package io.pointsman.controlplane.workflow;

import com.fasterxml.jackson.databind.JsonNode;
import io.pointsman.common.domain.Priority;
import io.pointsman.common.workflow.NodeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "workflow_nodes")
class WorkflowNode {

    @Id
    UUID id = UUID.randomUUID();
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "version_id")
    WorkflowVersion version;
    String nodeKey;
    String name;
    @Enumerated(EnumType.STRING)
    NodeType type;
    String taskType;
    @JdbcTypeCode(SqlTypes.JSON)
    JsonNode config;
    @Enumerated(EnumType.STRING)
    Priority priority;
    long timeoutMs;
    UUID queueId;
    UUID retryPolicyId;
    @Column(name = "position_x")
    double positionX;
    @Column(name = "position_y")
    double positionY;
}
