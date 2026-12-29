package io.flowforge.scheduler;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.flowforge.common.domain.Priority;
import io.flowforge.common.job.JobStore;
import io.flowforge.common.job.NewJob;
import io.flowforge.common.schedule.Cron;
import io.flowforge.common.support.Json;
import io.flowforge.common.support.Traces;
import io.flowforge.common.workflow.NodeType;
import io.flowforge.common.workflow.RunEngine;
import java.sql.Types;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Fires due schedules. The row lock keeps other instances away, and the planned time in the idempotency key makes a
 * second firing impossible even if the lock were to fail. Times missed while no scheduler was running are fired once,
 * not once per missed occurrence.
 */
@Component
class ScheduleTrigger {

    private record Due(UUID id, UUID organizationId, String name, UUID workflowId, String taskType, String payload, Priority priority, String cron,
                       String timezone, Instant nextFireAt) {
    }

    private static final Logger log = LoggerFactory.getLogger(ScheduleTrigger.class);
    private static final long TASK_TIMEOUT_MS = 60_000;

    private final JdbcClient jdbc;
    private final RunEngine runs;
    private final JobStore jobs;
    private final Json json;
    private final Traces traces;
    private final TransactionTemplate transaction;

    ScheduleTrigger(JdbcClient jdbc, RunEngine runs, JobStore jobs, Json json, Traces traces, TransactionTemplate transaction) {
        this.jdbc = jdbc;
        this.runs = runs;
        this.jobs = jobs;
        this.json = json;
        this.traces = traces;
        this.transaction = transaction;
    }

    @Scheduled(fixedDelay = 500)
    void fireDueSchedules() {
        for (UUID id : jdbc.sql("SELECT id FROM schedules WHERE enabled AND next_fire_at <= now() ORDER BY next_fire_at LIMIT 200").query(UUID.class).list()) {
            try {
                transaction.executeWithoutResult(tx -> lock(id).ifPresent(due -> finish(due, fire(due))));
            } catch (DataAccessException | IllegalStateException e) {
                // The schedule stays due and is tried again; the others must not wait for it.
                log.error("Schedule {} could not be fired", id, e);
            }
        }
    }

    private Optional<Due> lock(UUID id) {
        return jdbc.sql("SELECT * FROM schedules WHERE id = ? AND enabled AND next_fire_at <= now() FOR UPDATE SKIP LOCKED").param(id)
                .query(Due.class).optional();
    }

    /** @return why nothing was started, or null */
    private String fire(Due due) {
        String key = "schedule:" + due.id() + ":" + due.nextFireAt();
        String correlationId = UUID.randomUUID().toString();
        JsonNode payload = json.tree(due.payload());
        if (due.workflowId() != null) {
            try {
                runs.start(new RunEngine.StartRequest(due.organizationId(), due.workflowId(), payload, "SCHEDULE", key, correlationId,
                        traces.currentTraceParent()));
            } catch (RunEngine.NotRunnableException e) {
                log.warn("Schedule {} skipped: {}", due.id(), e.getMessage());
                return "Skipped " + due.nextFireAt() + ": " + e.getMessage();
            }
        } else {
            ObjectNode wrapped = JsonNodeFactory.instance.objectNode();
            wrapped.set("config", payload);
            wrapped.putObject("input");
            wrapped.putObject("upstream");
            jobs.submit(new NewJob(due.organizationId(), null, null, NodeType.TASK, due.name(), due.taskType(), null, null, due.priority(), wrapped,
                    TASK_TIMEOUT_MS, null, null, key, correlationId, traces.currentTraceParent()));
        }
        log.info("Schedule {} fired for {}", due.id(), due.nextFireAt());
        return null;
    }

    private void finish(Due due, String error) {
        Instant next = due.cron() == null ? null : new Cron(due.cron(), ZoneId.of(due.timezone())).next(Instant.now()).orElse(null);
        jdbc.sql("""
                UPDATE schedules SET last_fire_at = next_fire_at, next_fire_at = :next, enabled = :enabled, last_error = :error WHERE id = :id""")
                .param("next", next == null ? null : JobStore.utc(next), Types.TIMESTAMP_WITH_TIMEZONE).param("enabled", next != null)
                .param("error", error, Types.VARCHAR).param("id", due.id()).update();
    }
}
