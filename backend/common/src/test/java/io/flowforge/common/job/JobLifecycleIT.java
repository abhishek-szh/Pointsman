package io.flowforge.common.job;

import static org.assertj.core.api.Assertions.assertThat;

import io.flowforge.common.domain.JobStatus;
import io.flowforge.common.domain.Priority;
import io.flowforge.common.job.ExecutionStore.Claim;
import io.flowforge.common.job.ExecutionStore.Failure;
import io.flowforge.common.workflow.Graphs;
import io.flowforge.common.workflow.NodeType;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import testapp.PostgresTest;

class JobLifecycleIT extends PostgresTest {

    private static final Duration LEASE = Duration.ofSeconds(30);
    private static final Failure RETRYABLE = new Failure(JobStatus.FAILED, "BOOM", "it broke", true);

    @Autowired
    private JobStore jobs;
    @Autowired
    private ExecutionStore executions;

    private NewJob job(UUID org, String key, UUID policy) {
        return new NewJob(org, null, null, NodeType.TASK, "job", "echo", null, policy, Priority.NORMAL, Graphs.json("{}"), 1000, null,
                null, key, "corr", null);
    }

    private Claim start(UUID jobId, UUID worker) {
        return executions.claim(jobId, queue(jobId), worker, LEASE, LEASE).orElseThrow();
    }

    @Test
    void concurrentClaimsProduceExactlyOneOwner() throws Exception {
        UUID jobId = jobs.submit(job(organization(), null, null)).jobId();
        UUID dispatchId = queue(jobId);
        try (var pool = Executors.newFixedThreadPool(8)) {
            List<Callable<Optional<Claim>>> claims = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                UUID worker = worker(1, "echo");
                claims.add(() -> executions.claim(jobId, dispatchId, worker, LEASE, LEASE));
            }
            long won = 0;
            for (var result : pool.invokeAll(claims)) {
                won += result.get().isPresent() ? 1 : 0;
            }
            assertThat(won).isEqualTo(1);
        }
        assertThat(jdbc.sql("SELECT count(*) FROM job_executions WHERE job_id = ?").param(jobId).query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void outdatedDispatchCannotClaim() {
        UUID jobId = jobs.submit(job(organization(), null, null)).jobId();
        UUID old = queue(jobId);
        executions.handBack(jobId, old);
        queue(jobId);
        assertThat(executions.claim(jobId, old, worker(1, "echo"), LEASE, LEASE)).isEmpty();
    }

    @Test
    void lateResultOfALostLeaseIsDiscarded() {
        UUID worker = worker(1, "echo");
        UUID jobId = jobs.submit(job(organization(), null, null)).jobId();
        Claim lost = start(jobId, worker);
        executions.fail(lost.executionId(), new Failure(JobStatus.FAILED, "LEASE_EXPIRED", "worker gone", true));
        Claim second = start(jobId, worker);

        assertThat(executions.succeed(lost.executionId(), Graphs.json("{\"from\":\"zombie\"}"))).isFalse();
        assertThat(executions.renew(List.of(lost.executionId(), second.executionId()), LEASE))
                .extracting(ExecutionStore.Renewal::executionId).containsExactly(second.executionId());
        assertThat(status(jobId)).isEqualTo("RUNNING");
        assertThat(executions.succeed(second.executionId(), Graphs.json("{\"from\":\"owner\"}"))).isTrue();
        assertThat(jdbc.sql("SELECT result->>'from' FROM jobs WHERE id = ?").param(jobId).query(String.class).single()).isEqualTo("owner");
    }

    @Test
    void failsThroughRetriesIntoDeadLetterAndCanBeReplayed() {
        UUID worker = worker(1, "echo");
        UUID jobId = jobs.submit(job(organization(), null, null)).jobId(); // default policy: 3 attempts
        assertThat(executions.fail(start(jobId, worker).executionId(), RETRYABLE)).contains(JobStatus.RETRYING);
        assertThat(executions.fail(start(jobId, worker).executionId(), RETRYABLE)).contains(JobStatus.RETRYING);
        assertThat(executions.fail(start(jobId, worker).executionId(), RETRYABLE)).contains(JobStatus.DEAD_LETTERED);

        assertThat(jobs.replay(jobId)).isTrue();
        assertThat(jobs.replay(jobId)).as("already waiting").isFalse();
        Claim fourth = start(jobId, worker);
        assertThat(fourth.attempt()).isEqualTo(4);
        assertThat(executions.fail(fourth.executionId(), RETRYABLE)).as("fresh allowance").contains(JobStatus.RETRYING);
    }

    @Test
    void policyWithoutDeadLetterEndsAsTimedOut() {
        UUID org = organization();
        UUID jobId = jobs.submit(job(org, null, policy(org, "once", 1, false))).jobId();
        Failure timeout = new Failure(JobStatus.TIMED_OUT, "TIMEOUT", "too slow", true);
        assertThat(executions.fail(start(jobId, worker(1, "echo")).executionId(), timeout)).contains(JobStatus.TIMED_OUT);
    }

    @Test
    void cancellationStopsWaitingJobsAndFlagsRunningOnes() {
        UUID org = organization();
        UUID waiting = jobs.submit(job(org, null, null)).jobId();
        assertThat(jobs.cancel(waiting)).isTrue();
        assertThat(status(waiting)).isEqualTo("CANCELLED");

        UUID running = jobs.submit(job(org, null, null)).jobId();
        Claim claim = start(running, worker(1, "echo"));
        jobs.cancel(running);
        assertThat(status(running)).isEqualTo("RUNNING");
        assertThat(executions.renew(List.of(claim.executionId()), LEASE).getFirst().cancelRequested()).isTrue();
        assertThat(executions.fail(claim.executionId(), RETRYABLE)).as("no retry after cancel").contains(JobStatus.CANCELLED);
    }

    @Test
    void idempotencyKeyIsScopedToTheOrganization() {
        UUID org = organization();
        var first = jobs.submit(job(org, "order-1", null));
        var again = jobs.submit(job(org, "order-1", null));
        var other = jobs.submit(job(organization(), "order-1", null));
        assertThat(again).isEqualTo(new JobStore.Submission(first.jobId(), false));
        assertThat(other.created()).isTrue();
    }

    @Test
    void everyOutcomeIsAnnouncedThroughTheOutbox() {
        UUID jobId = jobs.submit(job(organization(), null, null)).jobId();
        executions.succeed(start(jobId, worker(1, "echo")).executionId(), Graphs.json("{}"));
        assertThat(jdbc.sql("SELECT topic FROM outbox_events WHERE message_key = ?").param(jobId.toString()).query(String.class).list())
                .containsExactly("flowforge.jobs.completed");
    }
}
