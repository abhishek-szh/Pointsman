package io.flowforge.controlplane.audit;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "audit_events")
class AuditEvent {

    @Id
    UUID id;
    UUID organizationId;
    UUID userId;
    String action;
    String resourceType;
    String resourceId;
    @JdbcTypeCode(SqlTypes.JSON)
    JsonNode details;
    Instant createdAt;

    protected AuditEvent() {
    }

    AuditEvent(UUID organizationId, UUID userId, String action, String resourceType, String resourceId, JsonNode details) {
        this.id = UUID.randomUUID();
        this.organizationId = organizationId;
        this.userId = userId;
        this.action = action;
        this.resourceType = resourceType;
        this.resourceId = resourceId;
        this.details = details;
        this.createdAt = Instant.now();
    }
}
