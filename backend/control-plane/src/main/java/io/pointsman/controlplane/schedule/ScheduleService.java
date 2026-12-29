package io.pointsman.controlplane.schedule;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import io.pointsman.common.domain.Priority;
import io.pointsman.common.schedule.Cron;
import io.pointsman.controlplane.audit.AuditService;
import io.pointsman.controlplane.security.CurrentUser;
import io.pointsman.controlplane.web.ApiException;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
class ScheduleService {

    /**
     * Exactly one of {@code workflowId} and {@code taskType}, and exactly one of {@code cron} and {@code runAt}.
     *
     * @param payload workflow input or task payload
     */
    record ScheduleRequest(@NotBlank @Size(max = 120) String name, UUID workflowId, @Pattern(regexp = "[a-z0-9._-]{1,80}") String taskType,
                           JsonNode payload, Priority priority, @Size(max = 120) String cron, @Size(max = 60) String timezone, Instant runAt,
                           boolean enabled) {
    }

    record ScheduleView(UUID id, String name, UUID workflowId, String workflowName, String taskType, JsonNode payload, Priority priority,
                        String cron, String timezone, boolean enabled, Instant nextFireAt, Instant lastFireAt, String lastError) {
    }

    private final ScheduleRepository schedules;
    private final AuditService audit;
    private final JdbcClient jdbc;

    ScheduleService(ScheduleRepository schedules, AuditService audit, JdbcClient jdbc) {
        this.schedules = schedules;
        this.audit = audit;
        this.jdbc = jdbc;
    }

    @PreAuthorize("hasRole('VIEWER')")
    @Transactional(readOnly = true)
    List<ScheduleView> list(CurrentUser user) {
        Map<UUID, String> names = jdbc.sql("SELECT id, name FROM workflows WHERE organization_id = ?").param(user.organizationId())
                .query((rs, n) -> Map.entry(rs.getObject(1, UUID.class), rs.getString(2))).list().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
        Function<ScheduleEntity, ScheduleView> view = s -> new ScheduleView(s.id, s.name, s.workflowId,
                s.workflowId == null ? null : names.get(s.workflowId), s.taskType, s.payload, s.priority, s.cron, s.timezone, s.enabled,
                s.nextFireAt, s.lastFireAt, s.lastError);
        return schedules.findByOrganizationIdOrderByName(user.organizationId()).stream().map(view).toList();
    }

    @PreAuthorize("hasRole('DEVELOPER')")
    UUID create(CurrentUser user, ScheduleRequest request) {
        ScheduleEntity schedule = new ScheduleEntity(user.organizationId());
        apply(user, schedule, request);
        schedules.saveAndFlush(schedule);
        audit.record(user, "SCHEDULE_CREATED", "schedule", schedule.id, Map.of("name", schedule.name));
        return schedule.id;
    }

    /** Also the way to enable or disable. The next fire time is always computed from now, so nothing is caught up. */
    @PreAuthorize("hasRole('DEVELOPER')")
    void update(CurrentUser user, UUID id, ScheduleRequest request) {
        ScheduleEntity schedule = find(user, id);
        apply(user, schedule, request);
        audit.record(user, "SCHEDULE_UPDATED", "schedule", id, Map.of("name", schedule.name, "enabled", schedule.enabled));
    }

    @PreAuthorize("hasRole('DEVELOPER')")
    void delete(CurrentUser user, UUID id) {
        ScheduleEntity schedule = find(user, id);
        schedules.delete(schedule);
        audit.record(user, "SCHEDULE_DELETED", "schedule", id, Map.of("name", schedule.name));
    }

    private ScheduleEntity find(CurrentUser user, UUID id) {
        return schedules.findByIdAndOrganizationId(id, user.organizationId()).orElseThrow(() -> ApiException.notFound("Schedule"));
    }

    private void apply(CurrentUser user, ScheduleEntity schedule, ScheduleRequest request) {
        if ((request.workflowId() == null) == (request.taskType() == null)) {
            throw ApiException.invalid("Choose either a workflow or a task type");
        }
        if (request.workflowId() != null && jdbc.sql("SELECT 1 FROM workflows WHERE id = ? AND organization_id = ?")
                .params(request.workflowId(), user.organizationId()).query().listOfRows().isEmpty()) {
            throw ApiException.invalid("Unknown workflow");
        }
        if (request.payload() != null && !request.payload().isObject()) {
            throw ApiException.invalid("payload must be a JSON object");
        }
        schedule.name = request.name();
        schedule.workflowId = request.workflowId();
        schedule.taskType = request.taskType();
        schedule.payload = request.payload() == null ? JsonNodeFactory.instance.objectNode() : request.payload();
        schedule.priority = request.priority() == null ? Priority.NORMAL : request.priority();
        schedule.timezone = request.timezone() == null ? "UTC" : request.timezone();
        schedule.cron = request.cron();
        schedule.nextFireAt = nextFire(request, schedule.timezone);
        schedule.enabled = request.enabled();
        schedule.lastError = null;
    }

    private static Instant nextFire(ScheduleRequest request, String timezone) {
        if ((request.cron() == null) == (request.runAt() == null)) {
            throw ApiException.invalid("Give either a cron expression or a run time");
        }
        ZoneId zone;
        try {
            zone = ZoneId.of(timezone);
        } catch (DateTimeException e) {
            throw ApiException.invalid("Unknown time zone " + timezone);
        }
        if (request.cron() == null) {
            return request.runAt();
        }
        try {
            return new Cron(request.cron(), zone).next(Instant.now())
                    .orElseThrow(() -> ApiException.invalid("This cron expression never matches a date"));
        } catch (IllegalArgumentException e) {
            throw ApiException.invalid(e.getMessage());
        }
    }
}
