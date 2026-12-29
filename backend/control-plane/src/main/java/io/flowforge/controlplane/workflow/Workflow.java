package io.flowforge.controlplane.workflow;

import io.flowforge.controlplane.web.ApiException;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "workflows")
class Workflow {

    enum Status { DRAFT, ACTIVE, PAUSED, INACTIVE }

    @Id
    UUID id;
    UUID organizationId;
    String name;
    String description;
    @Enumerated(EnumType.STRING)
    Status status;
    UUID activeVersionId;
    UUID createdBy;
    Instant createdAt;
    Instant updatedAt;
    @Version
    @Column(name = "lock_version")
    long revision;

    protected Workflow() {
    }

    Workflow(UUID organizationId, UUID createdBy) {
        this.id = UUID.randomUUID();
        this.organizationId = organizationId;
        this.createdBy = createdBy;
        this.status = Status.DRAFT;
        this.createdAt = Instant.now();
        this.updatedAt = createdAt;
    }

    void activate(UUID versionId) {
        activeVersionId = versionId;
        moveTo(Status.ACTIVE);
    }

    void pause() {
        require(status == Status.ACTIVE, "Only an active workflow can be paused");
        moveTo(Status.PAUSED);
    }

    void resume() {
        require(status == Status.PAUSED, "Only a paused workflow can be resumed");
        moveTo(Status.ACTIVE);
    }

    void deactivate() {
        require(status == Status.ACTIVE || status == Status.PAUSED, "The workflow is not active");
        moveTo(Status.INACTIVE);
    }

    private void moveTo(Status next) {
        status = next;
        updatedAt = Instant.now();
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw ApiException.conflict(message);
        }
    }
}
