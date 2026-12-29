package io.pointsman.controlplane.queue;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "retry_policies")
class RetryPolicy {

    @Id
    UUID id;
    UUID organizationId;
    String name;
    int maxAttempts;
    long initialDelayMs;
    double multiplier;
    long maxDelayMs;
    boolean deadLetter;
    Instant createdAt = Instant.now();

    protected RetryPolicy() {
    }

    RetryPolicy(UUID organizationId) {
        this.id = UUID.randomUUID();
        this.organizationId = organizationId;
    }
}
