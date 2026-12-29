package io.flowforge.controlplane.schedule;

import com.fasterxml.jackson.databind.JsonNode;
import io.flowforge.common.domain.Priority;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.DynamicUpdate;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity(name = "Schedule")
@Table(name = "schedules")
@DynamicUpdate
class ScheduleEntity {

    @Id
    UUID id;
    UUID organizationId;
    String name;
    UUID workflowId;
    String taskType;
    @JdbcTypeCode(SqlTypes.JSON)
    JsonNode payload;
    @Enumerated(EnumType.STRING)
    Priority priority;
    String cron;
    String timezone;
    boolean enabled;
    Instant nextFireAt;
    Instant lastFireAt;
    String lastError;
    Instant createdAt = Instant.now();

    protected ScheduleEntity() {
    }

    ScheduleEntity(UUID organizationId) {
        this.id = UUID.randomUUID();
        this.organizationId = organizationId;
    }
}
