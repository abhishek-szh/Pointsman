package io.flowforge.worker;

import io.flowforge.common.job.ExecutionStore;
import io.flowforge.common.job.ExecutionStore.Claim;
import io.flowforge.common.messaging.JobMessage;
import io.flowforge.common.messaging.Topics;
import io.flowforge.common.support.Json;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Receives job hints and tries to claim them. One consumer group per topic, so that each priority has its own thread and
 * a rebalance of one topic does not disturb the others.
 */
@Component
class JobListener {

    private static final Logger log = LoggerFactory.getLogger(JobListener.class);

    private final Json json;
    private final TaskHandlers handlers;
    private final JobRunner runner;
    private final ExecutionStore executions;
    private final WorkerRegistry registry;
    private final WorkerProperties properties;
    private final Counter duplicates;
    private final Counter handedBack;

    JobListener(Json json, TaskHandlers handlers, JobRunner runner, ExecutionStore executions, WorkerRegistry registry,
                WorkerProperties properties, MeterRegistry meters) {
        this.json = json;
        this.handlers = handlers;
        this.runner = runner;
        this.executions = executions;
        this.registry = registry;
        this.properties = properties;
        this.duplicates = meters.counter("flowforge.worker.messages.stale");
        this.handedBack = meters.counter("flowforge.worker.jobs.handed.back");
    }

    @KafkaListener(topics = Topics.JOBS_HIGH, groupId = "flowforge-workers.high")
    void high(String message) throws InterruptedException {
        receive(message);
    }

    @KafkaListener(topics = Topics.JOBS_NORMAL, groupId = "flowforge-workers.normal")
    void normal(String message) throws InterruptedException {
        receive(message);
    }

    @KafkaListener(topics = Topics.JOBS_LOW, groupId = "flowforge-workers.low")
    void low(String message) throws InterruptedException {
        receive(message);
    }

    @KafkaListener(topics = Topics.JOBS_RETRY, groupId = "flowforge-workers.retry")
    void retry(String message) throws InterruptedException {
        receive(message);
    }

    private void receive(String payload) throws InterruptedException {
        JobMessage message = json.read(payload, JobMessage.class);
        MDC.put("correlationId", message.correlationId());
        try {
            if (!handlers.types().contains(message.taskType()) || !runner.acquireSlot(properties.slotWait())) {
                if (executions.handBack(message.jobId(), message.dispatchId())) {
                    handedBack.increment();
                    log.debug("Handed job {} back", message.jobId());
                }
                return;
            }
            claimAndStart(message);
        } finally {
            MDC.remove("correlationId");
        }
    }

    private void claimAndStart(JobMessage message) {
        boolean started = false;
        try {
            long claimedAt = System.nanoTime();
            Optional<Claim> claim = executions.claim(message.jobId(), message.dispatchId(), registry.id(), properties.lease(), properties.timeoutGrace());
            if (claim.isPresent()) {
                runner.start(claim.get(), claimedAt);
                started = true;
            } else {
                duplicates.increment();
                log.debug("Ignoring stale or duplicate message for job {}", message.jobId());
            }
        } finally {
            if (!started) {
                runner.releaseSlot();
            }
        }
    }
}
