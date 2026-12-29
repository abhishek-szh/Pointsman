package io.pointsman.scheduler;

import io.pointsman.common.messaging.JobEvent;
import io.pointsman.common.messaging.Topics;
import io.pointsman.common.support.Json;
import io.pointsman.common.workflow.RunEngine;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Moves workflow runs forward when their jobs end, and finds runs whose events never arrived. */
@Component
class RunOrchestrator {

    private record DelayNode(UUID id, UUID runId) {
    }

    private static final Logger log = LoggerFactory.getLogger(RunOrchestrator.class);

    private final RunEngine engine;
    private final JdbcClient jdbc;
    private final Json json;
    private final SchedulerProperties properties;

    RunOrchestrator(RunEngine engine, JdbcClient jdbc, Json json, SchedulerProperties properties) {
        this.engine = engine;
        this.jdbc = jdbc;
        this.json = json;
        this.properties = properties;
    }

    @KafkaListener(topics = {Topics.JOBS_COMPLETED, Topics.JOBS_FAILED}, groupId = "pointsman-run-orchestrator", concurrency = "3")
    void onJobEvent(String message) {
        JobEvent event = json.read(message, JobEvent.class);
        if (event.runId() != null && event.status().isTerminal()) {
            engine.advance(event.runId());
        }
    }

    @Scheduled(fixedDelay = 500)
    void finishElapsedDelays() {
        jdbc.sql("SELECT id, run_id FROM jobs WHERE kind = 'DELAY' AND status = 'PENDING' AND available_at <= now() ORDER BY available_at LIMIT 500")
                .query(DelayNode.class).list().forEach(node -> engine.completeDelay(node.runId(), node.id()));
    }

    /**
     * Safety net for lost events: recomputes quiet runs in which a job ended around or after the last progress, or
     * nothing is active any more. The minute of overlap covers transactions that were still open at that time.
     */
    @Scheduled(fixedDelay = 5000)
    void reconcile() {
        jdbc.sql("""
                SELECT r.id FROM workflow_runs r
                WHERE r.status = 'RUNNING' AND r.updated_at < now() - :quiet * interval '1 millisecond'
                  AND (EXISTS (SELECT 1 FROM jobs j WHERE j.run_id = r.id AND j.finished_at > r.updated_at - interval '1 minute')
                       OR NOT EXISTS (SELECT 1 FROM jobs j WHERE j.run_id = r.id AND j.status IN ('PENDING', 'QUEUED', 'RUNNING', 'RETRYING')))
                ORDER BY r.updated_at LIMIT 500""").param("quiet", properties.reconcileAfter().toMillis()).query(UUID.class).list()
                .forEach(id -> {
                    log.debug("Reconciling run {}", id);
                    engine.advance(id);
                });
    }
}
