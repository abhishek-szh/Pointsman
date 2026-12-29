package io.flowforge.worker;

import io.flowforge.common.job.ExecutionStore;
import io.flowforge.common.job.ExecutionStore.Renewal;
import io.flowforge.common.messaging.Outbox;
import io.flowforge.common.messaging.WorkerEvent;
import io.flowforge.common.support.Json;
import io.flowforge.worker.Attempt.StopReason;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Makes this worker known to the platform and keeps its leases alive. Starts before and stops after everything else, so
 * heartbeats continue while running jobs are drained.
 */
@Component
class WorkerRegistry implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(WorkerRegistry.class);

    private final UUID id = UUID.randomUUID();
    private final JdbcClient jdbc;
    private final ExecutionStore executions;
    private final JobRunner runner;
    private final TaskHandlers handlers;
    private final Outbox outbox;
    private final Json json;
    private final TransactionTemplate transaction;
    private final KafkaListenerEndpointRegistry listeners;
    private final WorkerProperties properties;
    private final ScheduledExecutorService heartbeats = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().name("heartbeat").factory());
    private final ScheduledExecutorService watchdog = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().name("lease-watchdog").factory());
    private volatile String status = "ONLINE";
    private volatile boolean running;

    WorkerRegistry(JdbcClient jdbc, ExecutionStore executions, JobRunner runner, TaskHandlers handlers, Outbox outbox, Json json,
                   TransactionTemplate transaction, KafkaListenerEndpointRegistry listeners, WorkerProperties properties) {
        this.jdbc = jdbc;
        this.executions = executions;
        this.runner = runner;
        this.handlers = handlers;
        this.outbox = outbox;
        this.json = json;
        this.transaction = transaction;
        this.listeners = listeners;
        this.properties = properties;
    }

    UUID id() {
        return id;
    }

    @Override
    public void start() {
        transaction.executeWithoutResult(tx -> {
            jdbc.sql("INSERT INTO workers (id, name, status, task_types, max_concurrency) VALUES (?, ?, 'ONLINE', ?, ?)")
                    .params(id, properties.name(), handlers.types().toArray(String[]::new), properties.concurrency()).update();
            outbox.workerEvent(WorkerEvent.of(id, properties.name(), WorkerEvent.Type.REGISTERED));
        });
        log.info("Registered worker {} ({}) with {} slots for {}", properties.name(), id, properties.concurrency(), handlers.types());
        long interval = properties.heartbeat().toMillis();
        heartbeats.scheduleWithFixedDelay(this::heartbeat, 0, interval, TimeUnit.MILLISECONDS);
        // On its own thread, because the heartbeat may be the very thing that hangs.
        watchdog.scheduleWithFixedDelay(this::stopExpired, interval, 500, TimeUnit.MILLISECONDS);
        running = true;
    }

    private void heartbeat() {
        try {
            Map<UUID, Attempt> attempts = runner.active();
            jdbc.sql("""
                    UPDATE workers SET status = :status, last_heartbeat_at = now(), active_count = :active, partitions = CAST(:partitions AS jsonb)
                    WHERE id = :id""").param("status", status).param("active", attempts.size()).param("partitions", json.write(partitions()))
                    .param("id", id).update();
            renewLeases(attempts);
        } catch (RuntimeException e) { // an escaping exception would end the schedule
            log.warn("Heartbeat failed", e);
        }
    }

    private void renewLeases(Map<UUID, Attempt> attempts) {
        long requestedAt = System.nanoTime();
        Map<UUID, Attempt> lost = new HashMap<>(attempts);
        for (Renewal renewal : executions.renew(attempts.keySet(), properties.lease())) {
            Attempt attempt = lost.remove(renewal.executionId());
            attempt.leaseRenewed(requestedAt, properties.lease());
            if (renewal.cancelRequested()) {
                attempt.stop(StopReason.CANCELLED);
            }
        }
        // Attempts that finished in the meantime are in here too; stopping them has no effect.
        lost.values().forEach(attempt -> attempt.stop(StopReason.LEASE_LOST));
    }

    private void stopExpired() {
        runner.active().values().stream().filter(Attempt::leaseExpired).forEach(attempt -> attempt.stop(StopReason.LEASE_LOST));
    }

    private Map<String, List<Integer>> partitions() {
        Map<String, List<Integer>> partitions = new HashMap<>();
        listeners.getListenerContainers().forEach(container -> {
            Collection<TopicPartition> assigned = container.getAssignedPartitions();
            if (assigned != null) {
                assigned.forEach(p -> partitions.computeIfAbsent(p.topic(), t -> new ArrayList<>()).add(p.partition()));
            }
        });
        return partitions;
    }

    /** Called first during shutdown: the dispatcher stops choosing this worker. */
    void drain() {
        changeStatus("DRAINING", WorkerEvent.Type.DRAINING);
    }

    @Override
    public void stop() {
        shutdown(heartbeats);
        shutdown(watchdog);
        changeStatus("OFFLINE", WorkerEvent.Type.OFFLINE);
        running = false;
    }

    private void changeStatus(String next, WorkerEvent.Type event) {
        status = next;
        try {
            transaction.executeWithoutResult(tx -> {
                jdbc.sql("UPDATE workers SET status = ?, active_count = ? WHERE id = ?").params(next, runner.active().size(), id).update();
                outbox.workerEvent(WorkerEvent.of(id, properties.name(), event));
            });
        } catch (RuntimeException e) { // shutdown must go on without the database
            log.warn("Could not report status {}", next, e);
        }
    }

    private static void shutdown(ExecutorService executor) {
        executor.shutdownNow();
        try {
            if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                log.warn("Heartbeat thread did not stop");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public int getPhase() {
        return JobRunner.PHASE - 1;
    }
}
