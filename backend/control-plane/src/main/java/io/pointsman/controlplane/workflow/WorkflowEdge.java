package io.pointsman.controlplane.workflow;

import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.util.UUID;

@Entity
@Table(name = "workflow_edges")
class WorkflowEdge {

    @Id
    UUID id = UUID.randomUUID();
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "version_id")
    WorkflowVersion version;
    String sourceKey;
    String targetKey;
    Boolean branch;
}
