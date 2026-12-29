package io.flowforge.worker;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import io.flowforge.common.domain.JobStatus;
import io.flowforge.common.job.ExecutionStore;
import io.flowforge.common.job.ExecutionStore.Claim;
import io.flowforge.common.job.ExecutionStore.Failure;
import io.flowforge.common.job.JobStore;
import io.flowforge.common.support.Json;
import io.flowforge.worker.Attempt.StopReason;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.context.SmartLifecycle;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;

/**
 * Runs claimed jobs on a bounded number of slots and records how they ended. A slot stays taken until its thread is
 * really done: a handler that ignores its interruption must not let the worker take on more than it can carry.
 */
@Component
class JobRunner implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(JobRunner.class);
    /** Lower than the Kafka containers, hence stopped after them. */
    static final int PHASE = 0;
    private static final int MAX_RESULT_CHARS = 256 * 1024;

    private final TaskHandlers handlers;
    private final ExecutionStore executions;
    private final JobStore jobs;
    private final Json json;
    private final WorkerProperties properties;
    private final ObservationRegistry observations;
    private final Timer queueLatency;
    private final Semaphore slots;
    private final Map<UUID, Attempt> active = new ConcurrentHashMap<>();
    private final ExecutorService threads = Executors.newCachedThreadPool(Thread.ofPlatform().name("job-", 1).factory());
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().name("job-timer").daemon().factory());
    private volatile boolean running;

    JobRunner(TaskHandlers handlers, ExecutionStore executions, JobStore jobs, Json json, WorkerProperties properties,
              ObservationRegistry observations, MeterRegistry meters) {
        this.handlers = handlers;
        this.executions = executions;
        this.jobs = jobs;
        this.json = json;
        this.properties = properties;
        this.observations = observations;
        this.slots = new Semaphore(properties.concurrency());
        this.queueLatency = Timer.builder("flowforge.job.queue.latency").description("From due to claimed").register(meters);
        Gauge.builder("flowforge.worker.active", active, Map::size).register(meters);
        Gauge.builder("flowforge.worker.slots", properties::concurrency).register(meters);
    }

    boolean acquireSlot(Duration wait) throws InterruptedException {
        return slots.tryAcquire(wait.toMillis(), TimeUnit.MILLISECONDS);
    }

    void releaseSlot() {
        slots.release();
    }

    Map<UUID, Attempt> active() {
        return Map.copyOf(active);
    }

    /** Runs a job on a slot the caller has acquired; the slot is given back when the job is done. */
    void start(Claim claim, long claimedAt) {
        Attempt attempt = new Attempt(claim, claimedAt, properties.lease());
        active.put(claim.executionId(), attempt);
        queueLatency.record((long) (claim.queueLatencySeconds() * 1000), TimeUnit.MILLISECONDS);
        Observation observation = Observation.createNotStarted("flowforge.job.execution", observations)
                .lowCardinalityKeyValue("task.type", claim.taskType())
                .highCardinalityKeyValue("job.id", claim.jobId().toString())
                .parentObservation(observations.getCurrentObservation());
        threads.execute(() -> {
            MDC.put("correlationId", claim.correlationId());
            MDC.put("jobId", claim.jobId().toString());
            try {
                observation.start();
                run(attempt, observation);
            } finally {
                observation.stop();
                active.remove(claim.executionId());
                slots.release();
                MDC.clear();
            }
        });
    }

    private void run(Attempt attempt, Observation observation) {
        Claim claim = attempt.claim();
        ScheduledFuture<?> timeout = timer.schedule(() -> attempt.stop(StopReason.TIMED_OUT), claim.timeoutMs(), TimeUnit.MILLISECONDS);
        JsonNode result = null;
        Throwable error = null;
        StopReason stopped;
        try (Observation.Scope ignored = observation.openScope()) {
            attempt.handlerStarts();
            result = handlers.get(claim.taskType()).execute(context(claim));
        } catch (Throwable e) { // a handler's Error must fail its job, not leave it to lease expiry
            error = e;
        } finally {
            stopped = attempt.handlerEnded();
            timeout.cancel(false);
        }
        JsonNode value = result == null ? JsonNodeFactory.instance.objectNode() : result;
        if (error == null && json.write(value).length() > MAX_RESULT_CHARS) {
            error = new PermanentTaskException("The result is larger than 256 KB");
        }
        observation.lowCardinalityKeyValue("outcome", error == null ? "SUCCEEDED" : stopped == null ? "FAILED" : stopped.name());
        if (error == null) {
            // Finished in spite of a stop request: the work is done, so that is what gets recorded.
            store(attempt, () -> executions.succeed(claim.executionId(), value));
        } else if (stopped == StopReason.LEASE_LOST) {
            log.warn("Stopped job {} because its lease was lost", claim.jobId());
        } else {
            Failure failure = toFailure(error, stopped, claim);
            log.info("Job {} attempt {} ended with {}", claim.jobId(), claim.attempt(), failure.code(), stopped == null ? error : null);
            store(attempt, () -> executions.fail(claim.executionId(), failure).isPresent());
        }
    }

    private static Failure toFailure(Throwable error, StopReason stopped, Claim claim) {
        String message = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
        if (stopped == null) {
            return new Failure(JobStatus.FAILED, error instanceof PermanentTaskException ? "PERMANENT_ERROR" : "TASK_ERROR", message,
                    !(error instanceof PermanentTaskException));
        }
        return switch (stopped) {
            case TIMED_OUT -> new Failure(JobStatus.TIMED_OUT, "TIMEOUT", "Exceeded the timeout of " + claim.timeoutMs() + " ms", true);
            case CANCELLED -> new Failure(JobStatus.CANCELLED, "CANCELLED", "Cancelled while running", false);
            case SHUTDOWN, LEASE_LOST -> new Failure(JobStatus.FAILED, "WORKER_SHUTDOWN", "The worker shut down before the task finished", true);
        };
    }

    private TaskContext context(Claim claim) {
        return new TaskContext(claim.jobId(), claim.organizationId(), claim.attempt(), claim.jobId().toString(), claim.payload().path("config"),
                claim.payload().path("input"), claim.payload().path("upstream"), message -> {
                    try {
                        jobs.log(claim.jobId(), "INFO", message);
                    } catch (DataAccessException | TransactionException e) {
                        log.warn("Could not store a log line of job {}: {}", claim.jobId(), message, e);
                    }
                });
    }

    /** Keeps trying while the lease lasts. Afterwards recovery decides, and a late result would be refused anyway. */
    private void store(Attempt attempt, BooleanSupplier write) {
        UUID jobId = attempt.claim().jobId();
        long delay = 100;
        while (true) {
            try {
                if (!write.getAsBoolean()) {
                    log.warn("The outcome of job {} was discarded because the attempt had already been ended", jobId);
                }
                return;
            } catch (DataAccessException | TransactionException e) {
                if (attempt.leaseExpired()) {
                    log.error("Could not store the outcome of job {} within its lease; it will be recovered and run again", jobId, e);
                    return;
                }
                log.warn("Could not store the outcome of job {}, trying again in {} ms", jobId, delay, e);
            }
            try {
                Thread.sleep(delay);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            delay = Math.min(2000, delay * 2);
        }
    }

    @Override
    public void start() {
        running = true;
    }

    /** Runs after the Kafka listeners stopped: lets jobs finish, then interrupts the rest so others can retry them soon. */
    @Override
    public void stop() {
        try {
            if (!slots.tryAcquire(properties.concurrency(), properties.shutdownGrace().toMillis(), TimeUnit.MILLISECONDS)) {
                log.warn("{} jobs did not finish in time and are interrupted", active.size());
                active.values().forEach(a -> a.stop(StopReason.SHUTDOWN));
                threads.shutdown();
                if (!threads.awaitTermination(5, TimeUnit.SECONDS)) {
                    log.warn("Some tasks ignore their interruption; their leases will expire");
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            threads.shutdownNow();
            timer.shutdownNow();
            running = false;
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public int getPhase() {
        return PHASE;
    }
}
