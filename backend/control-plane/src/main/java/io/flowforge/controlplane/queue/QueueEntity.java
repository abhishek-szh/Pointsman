package io.flowforge.controlplane.queue;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.DynamicUpdate;

/** The rate-limit columns belong to the dispatcher and are not mapped; DynamicUpdate keeps edits narrow. */
@Entity(name = "Queue")
@Table(name = "queues")
@DynamicUpdate
class QueueEntity {

    @Id
    UUID id;
    UUID organizationId;
    String name;
    int maxDepth;
    Integer maxConcurrency;
    Integer rateLimitPerMinute;
    boolean paused;
    Instant createdAt = Instant.now();

    protected QueueEntity() {
    }

    QueueEntity(UUID organizationId) {
        this.id = UUID.randomUUID();
        this.organizationId = organizationId;
    }
}
