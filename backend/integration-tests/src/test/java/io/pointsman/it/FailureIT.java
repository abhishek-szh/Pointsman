package io.pointsman.it;

import static io.pointsman.it.Tenant.attempts;
import static io.pointsman.it.Tenant.awaitAll;
import static org.assertj.core.api.Assertions.assertThat;

import io.pointsman.it.Platform.Service;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.Isolated;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.containers.GenericContainer;

/** Breaks one part of the platform at a time. Runs alone, because everybody else would notice. */
@Isolated
@Execution(ExecutionMode.SAME_THREAD)
class FailureIT {

    private static final Logger log = LoggerFactory.getLogger(FailureIT.class);
    private static final JdbcClient DB = Platform.JDBC;
    private final Tenant tenant = new Tenant();

    private List<UUID> jobsOn(String worker, List<UUID> jobs) {
        return DB.sql("""
                SELECT j.id FROM jobs j JOIN workers w ON w.id = j.assigned_worker_id
                WHERE j.id IN (:jobs) AND j.status = 'RUNNING' AND w.name = :worker""").param("jobs", jobs).param("worker", worker).query(UUID.class).list();
    }

    private static void whilePaused(GenericContainer<?> container, Runnable action) {
        var docker = container.getDockerClient();
        docker.pauseContainerCmd(container.getContainerId()).exec();
        try {
            action.run();
        } finally {
            docker.unpauseContainerCmd(container.getContainerId()).exec();
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void jobsOfAKilledWorkerAreRecoveredWithoutRepeatingTheirEffect() throws Exception {
        Service victim = Platform.startWorker("victim", "ledger.record");
        Platform.awaitReady(victim);
        Platform.awaitReachable("victim");
        // Booking happens at once, then the task lingers: killed now, the effect exists but its result was never stored.
        List<UUID> jobs = IntStream.range(0, 9).mapToObj(i -> tenant.job("ledger.record", "{\"account\":\"acc\",\"amount\":\"10.50\",\"holdMs\":3000}")).toList();
        Tenant.await(Duration.ofSeconds(20), () -> assertThat(jobsOn("victim", jobs)).hasSizeGreaterThanOrEqualTo(2));
        sleep(700);
        List<UUID> interrupted = jobsOn("victim", jobs);
        assertThat(interrupted).isNotEmpty();
        victim.kill();
        long killedAt = System.nanoTime();

        awaitAll(jobs, "SUCCEEDED", Duration.ofSeconds(60));
        log.info("Recovered {} jobs of a killed worker; all jobs done {} ms after the kill", interrupted.size(), (System.nanoTime() - killedAt) / 1_000_000);
        for (UUID job : interrupted) {
            assertThat(attempts(job)).isEqualTo(2);
            assertThat(DB.sql("SELECT error_code FROM job_executions WHERE job_id = ? AND attempt = 1").param(job).query(String.class).single()).isEqualTo("LEASE_EXPIRED");
            assertThat(DB.sql("SELECT result->>'booked' FROM jobs WHERE id = ?").param(job).query(String.class).single()).as("second attempt found the booking").isEqualTo("false");
            assertThat(DB.sql("SELECT count(*) FROM audit_events WHERE action = 'JOB_RECOVERED' AND resource_id = ?").param(job.toString()).query(Integer.class).single()).isEqualTo(1);
        }
        List<String> keys = jobs.stream().map(UUID::toString).toList();
        assertThat(DB.sql("SELECT count(*) FROM ledger_entries WHERE idempotency_key IN (:k)").param("k", keys).query(Integer.class).single()).isEqualTo(9);
        Tenant.await(Duration.ofSeconds(20), () -> assertThat(DB.sql("SELECT status FROM workers WHERE name = 'victim'").query(String.class).single()).isEqualTo("OFFLINE"));
    }

    @RepeatedTest(5) // a race between renewal and recovery is part of what is tested
    void aJobThatKeepsKillingItsWorkerEndsInTheDeadLetterQueue() {
        // Stands in for repeated crashes: every claim's lease is expired by hand.
        UUID job = tenant.job("sleep", "{\"durationMs\":20000}", ",\"retryPolicyId\":\"" + tenant.retryPolicy(2, 0) + "\"");
        // The worker is alive and may renew before recovery looks, so keep at it until recovery has won twice.
        Tenant.await(Duration.ofSeconds(40), () -> {
            DB.sql("UPDATE job_executions SET lease_expires_at = now() - interval '1 hour' WHERE job_id = ? AND status = 'RUNNING'").param(job).update();
            assertThat(Tenant.status(job)).isEqualTo("DEAD_LETTERED");
        });
        assertThat(DB.sql("SELECT error_code FROM job_executions WHERE job_id = ? ORDER BY attempt").param(job).query(String.class).list())
                .containsExactly("LEASE_EXPIRED", "LEASE_EXPIRED");
        assertThat(attempts(job)).isEqualTo(2);
    }

    @Test
    void gracefulShutdownFinishesRunningJobs() throws Exception {
        Service leaving = Platform.startWorker("leaving", "sleep");
        Platform.awaitReady(leaving);
        Platform.awaitReachable("leaving");
        List<UUID> jobs = IntStream.range(0, 9).mapToObj(i -> tenant.job("sleep", "{\"durationMs\":2500}")).toList();
        Tenant.await(Duration.ofSeconds(20), () -> assertThat(jobsOn("leaving", jobs)).isNotEmpty());
        List<UUID> running = jobsOn("leaving", jobs);
        leaving.terminate();
        assertThat(DB.sql("SELECT status FROM workers WHERE name = 'leaving'").query(String.class).single()).isEqualTo("OFFLINE");
        assertThat(running).allSatisfy(job -> {
            assertThat(Tenant.status(job)).isEqualTo("SUCCEEDED");
            assertThat(attempts(job)).isEqualTo(1);
        });
        awaitAll(jobs, "SUCCEEDED", Duration.ofSeconds(40));
    }

    @Test
    void acceptsJobsWhileKafkaIsAwayAndRunsThemAfterwards() {
        List<UUID> jobs = new java.util.ArrayList<>();
        whilePaused(Platform.KAFKA, () -> {
            IntStream.range(0, 20).forEach(i -> jobs.add(tenant.job("echo", "{}")));
            sleep(8000);
        });
        awaitAll(jobs, "SUCCEEDED", Duration.ofSeconds(90));
    }

    @Test
    void worksWithoutRedis() {
        whilePaused(Platform.REDIS, () -> {
            UUID job = tenant.job("echo", "{}");
            Tenant.awaitStatus(job, "SUCCEEDED");
            assertThat(tenant.ok("GET", "/dashboard/overview", null).get("succeeded").asInt()).isEqualTo(1);
        });
    }

    @Test
    void survivesADatabaseOutageWithoutLosingJobs() {
        List<UUID> jobs = IntStream.range(0, 12).mapToObj(i -> tenant.job("sleep", "{\"durationMs\":1500}")).toList();
        sleep(500);
        whilePaused(Platform.POSTGRES, () -> sleep(8000)); // longer than the lease
        awaitAll(jobs, "SUCCEEDED", Duration.ofSeconds(90));
        assertThat(DB.sql("SELECT count(*) FROM job_executions WHERE job_id IN (:jobs) AND status = 'SUCCEEDED'").param("jobs", jobs).query(Integer.class).single())
                .as("exactly one accepted result per job").isEqualTo(12);
    }

    @Test
    void remainingSchedulerCarriesOnAfterACrash() throws Exception {
        Service extra = Platform.startScheduler("scheduler-crash");
        Platform.awaitReady(extra);
        List<UUID> jobs = IntStream.range(0, 60).mapToObj(i -> tenant.job("sleep", "{\"durationMs\":100}")).toList();
        extra.kill();
        awaitAll(jobs, "SUCCEEDED", Duration.ofSeconds(60));
        assertThat(DB.sql("SELECT max(attempt) FROM jobs WHERE id IN (:jobs)").param("jobs", jobs).query(Integer.class).single()).isEqualTo(1);
    }
}
