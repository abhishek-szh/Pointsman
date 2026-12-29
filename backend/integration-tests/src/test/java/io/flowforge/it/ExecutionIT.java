package io.flowforge.it;

import static io.flowforge.it.Tenant.attempts;
import static io.flowforge.it.Tenant.awaitAll;
import static io.flowforge.it.Tenant.awaitStatus;
import static io.flowforge.it.Tenant.status;
import static io.flowforge.it.Tenant.workersOf;
import static org.assertj.core.api.Assertions.assertThat;

import io.flowforge.common.messaging.Topics;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.stream.IntStream;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

class ExecutionIT {

    private static final JdbcClient DB = Platform.JDBC;
    private final Tenant tenant = new Tenant();

    private static String task(String key, String type, String config) {
        return "{\"key\":\"%s\",\"name\":\"%s\",\"type\":\"TASK\",\"taskType\":\"%s\",\"config\":%s}".formatted(key, key, type, config);
    }

    private static String edge(String from, String to, String branch) {
        return "{\"source\":\"%s\",\"target\":\"%s\"%s}".formatted(from, to, branch == null ? "" : ",\"branch\":" + branch);
    }

    private String runStatus(UUID run) {
        return tenant.ok("GET", "/runs/" + run, null).get("run").get("status").asText();
    }

    @Test
    void runsAJobAndStoresItsResult() {
        UUID job = tenant.job("compute.primes", "{\"limit\":1000}");
        awaitStatus(job, "SUCCEEDED");
        var view = tenant.ok("GET", "/jobs/" + job, null);
        assertThat(view.get("result").get("primes").asInt()).isEqualTo(168);
        assertThat(view.get("executions")).hasSize(1);
        assertThat(view.get("executions").get(0).get("workerName").asText()).startsWith("worker-");
    }

    @Test
    void pushesUpdatesToTheOwnOrganizationOnly() throws Exception {
        UUID policy = tenant.retryPolicy(1, 0);
        try (var lines = tenant.events()) {
            new Tenant().job("echo", "{}"); // somebody else's job must not show up
            UUID failing = tenant.job("test.fail", "{\"failures\":1}", ",\"retryPolicyId\":\"" + policy + "\"");
            String update = lines.filter(l -> l.startsWith("data:") && !l.contains("\"jobs\":0")).findFirst().orElseThrow();
            assertThat(update).contains("\"jobs\":1", failing.toString(), "DEAD_LETTERED");
        }
    }

    @Test
    void sharesWorkBetweenWorkersAndRunsEachJobOnce() {
        List<UUID> jobs = IntStream.range(0, 40).mapToObj(i -> tenant.job("sleep", "{\"durationMs\":200}")).toList();
        awaitAll(jobs, "SUCCEEDED", Duration.ofSeconds(40));
        assertThat(workersOf(jobs)).hasSize(40).contains("worker-1", "worker-2");
    }

    @Test
    void executesAWorkflowWithParallelBranchesConditionAndDelay() {
        String nodes = String.join(",", task("start", "echo", "{\"score\":7}"), task("left", "sleep", "{\"durationMs\":1500}"),
                task("right", "sleep", "{\"durationMs\":1500}"),
                "{\"key\":\"check\",\"name\":\"check\",\"type\":\"CONDITION\",\"config\":{\"source\":\"nodes.start.score\",\"operator\":\"GT\",\"value\":5}}",
                "{\"key\":\"pause\",\"name\":\"pause\",\"type\":\"DELAY\",\"config\":{\"delaySeconds\":1}}",
                task("never", "echo", "{}"), task("end", "echo", "{}"));
        String edges = String.join(",", edge("start", "left", null), edge("start", "right", null), edge("left", "check", null), edge("right", "check", null),
                edge("check", "pause", "true"), edge("check", "never", "false"), edge("pause", "end", null), edge("never", "end", null));
        UUID run = tenant.run(tenant.workflow(nodes, edges), "{}");
        Tenant.await(Duration.ofSeconds(40), () -> assertThat(runStatus(run)).isEqualTo("SUCCEEDED"));

        record Node(String nodeKey, Instant startedAt, Instant finishedAt) {
        }
        Map<String, Node> byKey = DB.sql("SELECT node_key, started_at, finished_at FROM jobs WHERE run_id = ?").param(run).query(Node.class).list().stream()
                .collect(java.util.stream.Collectors.toMap(Node::nodeKey, n -> n));
        assertThat(byKey.keySet()).containsExactlyInAnyOrder("start", "left", "right", "check", "pause", "end");
        assertThat(byKey.get("left").startedAt()).as("branches overlap").isBefore(byKey.get("right").finishedAt());
        assertThat(byKey.get("right").startedAt()).isBefore(byKey.get("left").finishedAt());
        assertThat(byKey.get("end").startedAt()).as("delay kept").isAfter(byKey.get("check").finishedAt().plusMillis(900));
    }

    @Test
    void sendsJobsOnlyToWorkersThatSupportThem() {
        List<UUID> jobs = IntStream.range(0, 10).mapToObj(i -> tenant.job("test.fail", "{\"failures\":0}")).toList();
        awaitAll(jobs, "SUCCEEDED", Duration.ofSeconds(40));
        assertThat(workersOf(jobs)).containsOnly("worker-1");
    }

    @Test
    void duplicateAndMalformedMessagesDoNoHarm() throws Exception {
        UUID job = tenant.job("sleep", "{\"durationMs\":1500}");
        awaitStatus(job, "RUNNING");
        UUID dispatchId = DB.sql("SELECT dispatch_id FROM jobs WHERE id = ?").param(job).query(UUID.class).single();
        String duplicate = """
                {"schemaVersion":1,"jobId":"%s","dispatchId":"%s","organizationId":"%s","taskType":"sleep","priority":"NORMAL","correlationId":"x"}"""
                .formatted(job, dispatchId, UUID.randomUUID());
        String poison = "{not json " + UUID.randomUUID();
        Properties properties = new Properties();
        properties.put("bootstrap.servers", Platform.KAFKA.getBootstrapServers());
        try (var producer = new KafkaProducer<>(properties, new StringSerializer(), new StringSerializer())) {
            for (int partition = 0; partition < 12; partition++) {
                producer.send(new ProducerRecord<>(Topics.JOBS_NORMAL, partition, "k", duplicate)).get();
                producer.send(new ProducerRecord<>(Topics.JOBS_NORMAL, partition, "k", poison)).get();
            }
        }
        awaitStatus(job, "SUCCEEDED");
        awaitStatus(tenant.job("echo", "{}"), "SUCCEEDED"); // partitions are not blocked
        assertThat(DB.sql("SELECT count(*) FROM job_executions WHERE job_id = ?").param(job).query(Integer.class).single()).isEqualTo(1);
        assertThat(countPoison(poison)).isEqualTo(12);
    }

    private static int countPoison(String payload) {
        Properties properties = new Properties();
        properties.put("bootstrap.servers", Platform.KAFKA.getBootstrapServers());
        properties.put("group.id", UUID.randomUUID().toString());
        properties.put("auto.offset.reset", "earliest");
        int found = 0;
        try (var consumer = new KafkaConsumer<>(properties, new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(List.of(Topics.POISON));
            Instant end = Instant.now().plusSeconds(20);
            while (found < 12 && Instant.now().isBefore(end)) {
                for (var message : consumer.poll(Duration.ofMillis(200))) {
                    found += message.value().equals(payload) ? 1 : 0;
                }
            }
        }
        return found;
    }

    @Test
    void higherPrioritiesOvertake() {
        UUID queue = tenant.queue(",\"maxConcurrency\":1");
        String name = tenant.ok("GET", "/queues", null).findValuesAsText("name").stream().filter(n -> !n.equals("default")).findFirst().orElseThrow();
        String update = "{\"name\":\"" + name + "\",\"maxDepth\":100,\"maxConcurrency\":1,\"paused\":%s}";
        tenant.ok("PUT", "/queues/" + queue, update.formatted(true));
        List<UUID> jobs = new ArrayList<>();
        for (String priority : List.of("LOW", "NORMAL", "HIGH", "LOW", "NORMAL", "HIGH")) {
            jobs.add(tenant.job("echo", "{}", ",\"priority\":\"%s\",\"queueId\":\"%s\"".formatted(priority, queue)));
        }
        tenant.ok("PUT", "/queues/" + queue, update.formatted(false));
        awaitAll(jobs, "SUCCEEDED", Duration.ofSeconds(40));
        assertThat(DB.sql("SELECT priority FROM jobs WHERE queue_id = ? ORDER BY started_at").param(queue).query(String.class).list())
                .containsExactly("HIGH", "HIGH", "NORMAL", "NORMAL", "LOW", "LOW");
    }

    @Test
    void enforcesTheConcurrencyLimitOfAQueue() {
        UUID queue = tenant.queue(",\"maxConcurrency\":2");
        List<UUID> jobs = IntStream.range(0, 8).mapToObj(i -> tenant.job("sleep", "{\"durationMs\":300}", ",\"queueId\":\"" + queue + "\"")).toList();
        awaitAll(jobs, "SUCCEEDED", Duration.ofSeconds(40));
        int peak = DB.sql("""
                SELECT max(n) FROM (SELECT (SELECT count(*) FROM job_executions o WHERE o.job_id IN (:jobs)
                                              AND o.started_at <= e.started_at AND o.finished_at > e.started_at) AS n
                                    FROM job_executions e WHERE e.job_id IN (:jobs)) peaks""").param("jobs", jobs).query(Integer.class).single();
        assertThat(peak).isEqualTo(2);
    }

    @Test
    void enforcesTheRateLimitOfAQueue() {
        UUID queue = tenant.queue(",\"rateLimitPerMinute\":120"); // two per second
        List<UUID> jobs = IntStream.range(0, 9).mapToObj(i -> tenant.job("echo", "{}", ",\"queueId\":\"" + queue + "\"")).toList();
        awaitAll(jobs, "SUCCEEDED", Duration.ofSeconds(40));
        double seconds = DB.sql("SELECT extract(epoch FROM max(queued_at) - min(queued_at)) FROM jobs WHERE queue_id = ?").param(queue)
                .query(Double.class).single();
        assertThat(seconds).as("9 jobs, 2 at once, then 2 per second").isBetween(3.0, 8.0);
    }

    @Test
    void cancelsARunningJobQuickly() {
        UUID job = tenant.job("sleep", "{\"durationMs\":60000}", ",\"timeoutMs\":120000");
        awaitStatus(job, "RUNNING");
        tenant.ok("POST", "/jobs/" + job + "/cancel", null);
        awaitAll(List.of(job), "CANCELLED", Duration.ofSeconds(5));
        assertThat(attempts(job)).isEqualTo(1);
    }

    @Test
    void cancellingARunReachesItsRunningJobs() {
        UUID run = tenant.run(tenant.workflow(task("a", "sleep", "{\"durationMs\":50000}") + "," + task("b", "echo", "{}"), edge("a", "b", null)), "{}");
        UUID job = DB.sql("SELECT id FROM jobs WHERE run_id = ?").param(run).query(UUID.class).single();
        awaitStatus(job, "RUNNING");
        tenant.ok("POST", "/runs/" + run + "/cancel", null);
        awaitAll(List.of(job), "CANCELLED", Duration.ofSeconds(5));
        assertThat(DB.sql("SELECT count(*) FROM jobs WHERE run_id = ?").param(run).query(Integer.class).single()).as("b never started").isEqualTo(1);
    }

    @Test
    void retriesWithBackoffUntilItWorks() {
        UUID job = tenant.job("test.fail", "{\"failures\":2}", ",\"retryPolicyId\":\"" + tenant.retryPolicy(5, 500) + "\"");
        awaitStatus(job, "SUCCEEDED");
        assertThat(attempts(job)).isEqualTo(3);
        List<Double> gaps = DB.sql("""
                SELECT extract(epoch FROM started_at - lag(finished_at) OVER (ORDER BY attempt)) FROM job_executions WHERE job_id = ? ORDER BY attempt OFFSET 1""")
                .param(job).query(Double.class).list();
        assertThat(gaps.get(0)).isGreaterThan(0.39);
        assertThat(gaps.get(1)).as("delay doubles").isGreaterThan(0.79);
    }

    @Test
    void deadLettersAfterTheLastAttemptAndReplaysOnRequest() {
        UUID policy = tenant.retryPolicy(2, 100);
        UUID exhausted = tenant.job("test.fail", "{\"failures\":2}", ",\"retryPolicyId\":\"" + policy + "\"");
        UUID permanent = tenant.job("test.fail", "{\"failures\":1,\"permanent\":true}", ",\"retryPolicyId\":\"" + policy + "\"");
        awaitAll(List.of(exhausted, permanent), "DEAD_LETTERED", Duration.ofSeconds(40));
        assertThat(attempts(exhausted)).isEqualTo(2);
        assertThat(attempts(permanent)).as("no pointless retry").isEqualTo(1);
        assertThat(tenant.ok("GET", "/jobs?status=DEAD_LETTERED", null).get("total").asInt()).isEqualTo(2);

        tenant.ok("POST", "/jobs/" + exhausted + "/replay", null);
        awaitStatus(exhausted, "SUCCEEDED");
        assertThat(attempts(exhausted)).isEqualTo(3);
    }

    @Test
    void timesOutSlowTasks() {
        UUID job = tenant.job("sleep", "{\"durationMs\":30000}", ",\"timeoutMs\":500,\"retryPolicyId\":\"" + tenant.retryPolicy(2, 100) + "\"");
        awaitStatus(job, "DEAD_LETTERED");
        assertThat(DB.sql("SELECT status FROM job_executions WHERE job_id = ?").param(job).query(String.class).list()).containsExactly("TIMED_OUT", "TIMED_OUT");
    }

    @Test
    void pausedWorkflowsStartNothingUntilResumed() throws Exception {
        UUID workflow = tenant.workflow(task("a", "sleep", "{\"durationMs\":1500}") + "," + task("b", "echo", "{}"), edge("a", "b", null));
        UUID run = tenant.run(workflow, "{}");
        awaitStatus(DB.sql("SELECT id FROM jobs WHERE run_id = ?").param(run).query(UUID.class).single(), "RUNNING");
        tenant.ok("POST", "/workflows/" + workflow + "/pause", null);
        Tenant.await(Duration.ofSeconds(20), () -> assertThat(DB.sql("SELECT count(*) FROM jobs WHERE run_id = ?").param(run).query(Integer.class).single()).isEqualTo(2));
        UUID second = DB.sql("SELECT id FROM jobs WHERE run_id = ? AND node_key = 'b'").param(run).query(UUID.class).single();
        Thread.sleep(1500);
        assertThat(status(second)).isEqualTo("PENDING");
        tenant.ok("POST", "/workflows/" + workflow + "/resume", null);
        Tenant.await(Duration.ofSeconds(20), () -> assertThat(runStatus(run)).isEqualTo("SUCCEEDED"));
    }
}
