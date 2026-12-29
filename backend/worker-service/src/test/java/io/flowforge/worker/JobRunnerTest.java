package io.flowforge.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import io.flowforge.common.domain.JobStatus;
import io.flowforge.common.job.ExecutionStore;
import io.flowforge.common.job.ExecutionStore.Claim;
import io.flowforge.common.job.ExecutionStore.Failure;
import io.flowforge.common.job.JobStore;
import io.flowforge.common.support.Json;
import io.flowforge.worker.Attempt.StopReason;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.TransientDataAccessResourceException;

class JobRunnerTest {

    interface Body {
        JsonNode run(TaskContext context) throws Exception;
    }

    private static final Duration SHORT = Duration.ofMillis(100);
    private final ExecutionStore executions = mock(ExecutionStore.class);
    private JobRunner runner;

    private Claim run(Body body, long timeoutMs) throws InterruptedException {
        TaskHandler handler = new TaskHandler() {
            @Override
            public String type() {
                return "t";
            }

            @Override
            public JsonNode execute(TaskContext context) throws Exception {
                return body.run(context);
            }
        };
        var properties = new WorkerProperties("w", 1, Set.of(), SHORT, Duration.ofSeconds(5), SHORT, SHORT, SHORT, false);
        runner = new JobRunner(new TaskHandlers(List.of(handler), properties), executions, mock(JobStore.class), new Json(new ObjectMapper()),
                properties, ObservationRegistry.create(), new SimpleMeterRegistry());
        assertThat(runner.acquireSlot(SHORT)).isTrue();
        Claim claim = new Claim(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "n", "t", JsonNodeFactory.instance.objectNode(), 1,
                timeoutMs, "corr", 0);
        runner.start(claim, System.nanoTime());
        return claim;
    }

    private void verifyFailure(Claim claim, JobStatus status, String code, boolean retryable) {
        verify(executions, timeout(2000)).fail(eq(claim.executionId()),
                argThat((Failure f) -> f.status() == status && f.code().equals(code) && f.retryable() == retryable));
    }

    @AfterEach
    void stop() {
        runner.stop();
    }

    @Test
    void timesOutAndFreesTheSlotOnlyWhenTheThreadIsDone() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        Claim claim = run(context -> {
            try {
                Thread.sleep(10_000);
            } catch (InterruptedException e) {
                release.await(); // clean-up that takes a while
                throw e;
            }
            return null;
        }, 50);
        assertThat(runner.acquireSlot(Duration.ofMillis(300))).as("handler still busy").isFalse();
        release.countDown();
        verifyFailure(claim, JobStatus.TIMED_OUT, "TIMEOUT", true);
        assertThat(runner.acquireSlot(Duration.ofSeconds(2))).isTrue();
        runner.releaseSlot();
    }

    @Test
    void distinguishesPermanentFromRetryableErrors() throws Exception {
        verifyFailure(run(context -> {
            throw new PermanentTaskException("no");
        }, 1000), JobStatus.FAILED, "PERMANENT_ERROR", false);
        runner.stop();
        verifyFailure(run(context -> {
            throw new StackOverflowError();
        }, 1000), JobStatus.FAILED, "TASK_ERROR", true);
    }

    @Test
    void reportsNothingAfterLosingTheLease() throws Exception {
        Claim claim = run(context -> {
            Thread.sleep(10_000);
            return null;
        }, 10_000);
        runner.active().get(claim.executionId()).stop(StopReason.LEASE_LOST);
        verify(executions, after(300).never()).fail(any(), any());
        verify(executions, never()).succeed(any(), any());
    }

    @Test
    void cancellationIsReportedAsSuch() throws Exception {
        Claim claim = run(context -> {
            Thread.sleep(10_000);
            return null;
        }, 10_000);
        runner.active().get(claim.executionId()).stop(StopReason.CANCELLED);
        verifyFailure(claim, JobStatus.CANCELLED, "CANCELLED", false);
    }

    @Test
    void keepsTryingToStoreTheResult() throws Exception {
        when(executions.succeed(any(), any())).thenThrow(new TransientDataAccessResourceException("down"))
                .thenThrow(new TransientDataAccessResourceException("down")).thenReturn(true);
        run(context -> JsonNodeFactory.instance.objectNode().put("ok", true), 1000);
        verify(executions, timeout(3000).times(3)).succeed(any(), any());
    }

    @Test
    void shutdownInterruptsWhatDoesNotFinishInTime() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        Claim claim = run(context -> {
            started.countDown();
            Thread.sleep(10_000);
            return null;
        }, 10_000);
        started.await();
        runner.stop();
        verifyFailure(claim, JobStatus.FAILED, "WORKER_SHUTDOWN", true);
    }
}
