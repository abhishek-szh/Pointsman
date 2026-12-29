package io.flowforge.it;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.awaitility.Awaitility;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.lifecycle.Startables;

/**
 * The whole platform as separate operating system processes, started from the jars that also go into the images. Tests
 * can therefore kill a worker the way a node failure would. Timeouts are shortened, everything else is as shipped.
 */
final class Platform {

    /** A running service. */
    record Service(String name, Process process, int port) {

        /** SIGKILL: no shutdown hook, no goodbye. */
        void kill() throws InterruptedException {
            process.destroyForcibly().waitFor();
        }

        /** SIGTERM, as an orchestrator would send. */
        void terminate() throws InterruptedException {
            process.destroy();
            if (!process.waitFor(60, TimeUnit.SECONDS)) {
                throw new IllegalStateException(name + " did not shut down");
            }
        }
    }

    /** A class of its own, so that it still works if starting the platform fails. */
    private static final class Reaper {
        static final List<Process> PROCESSES = new CopyOnWriteArrayList<>();

        static {
            Runtime.getRuntime().addShutdownHook(new Thread(() -> PROCESSES.forEach(Process::destroyForcibly)));
        }
    }

    private static final Logger log = LoggerFactory.getLogger(Platform.class);
    static final String ALL_BUT_FAIL = "echo,sleep,ledger.record,compute.primes,http.request";

    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine").withDatabaseName("flowforge");
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7.4-alpine").withExposedPorts(6379);
    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:3.9.1");

    static final Service CONTROL_PLANE;
    static final List<Service> SCHEDULERS;
    static final List<Service> WORKERS;
    static final JdbcClient JDBC;

    static {
        Startables.deepStart(POSTGRES, REDIS, KAFKA).join();
        CONTROL_PLANE = launch("control-plane", "control-plane", Map.of());
        SCHEDULERS = List.of(launch("scheduler-service", "scheduler-1", Map.of()), launch("scheduler-service", "scheduler-2", Map.of()));
        WORKERS = List.of(startWorker("worker-1", ""), startWorker("worker-2", ALL_BUT_FAIL));
        Stream.concat(Stream.of(CONTROL_PLANE), Stream.concat(SCHEDULERS.stream(), WORKERS.stream())).forEach(Platform::awaitReady);
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(POSTGRES.getJdbcUrl());
        config.setUsername(POSTGRES.getUsername());
        config.setPassword(POSTGRES.getPassword());
        config.setMaximumPoolSize(10);
        JDBC = JdbcClient.create(new HikariDataSource(config));
        awaitReachable("worker-1");
        awaitReachable("worker-2");
    }

    private Platform() {
    }

    static Service startWorker(String name, String taskTypes) {
        return launch("worker-service", name, Map.of("WORKER_NAME", name, "WORKER_TASK_TYPES", taskTypes));
    }

    static Service startScheduler(String name) {
        return launch("scheduler-service", name, Map.of());
    }

    private static Service launch(String module, String name, Map<String, String> environment) {
        try {
            int port = freePort();
            Path target = Path.of("..", module, "target");
            Path jar;
            try (Stream<Path> files = Files.list(target)) {
                jar = files.filter(f -> f.toString().endsWith("-app.jar")).findFirst().orElseThrow(() -> new IllegalStateException("Build first: no app jar in " + target));
            }
            Map<String, String> env = new HashMap<>(Map.of(
                    "DB_URL", POSTGRES.getJdbcUrl(), "DB_USER", POSTGRES.getUsername(), "DB_PASSWORD", POSTGRES.getPassword(), "DB_POOL_SIZE", "8",
                    "KAFKA_BOOTSTRAP_SERVERS", KAFKA.getBootstrapServers(), "REDIS_HOST", REDIS.getHost(),
                    "REDIS_PORT", String.valueOf(REDIS.getMappedPort(6379)), "JWT_SECRET", "integration-test-secret-0123456789abcdef",
                    "PORT", String.valueOf(port), "API_RATE_LIMIT_PER_MINUTE", "100000"));
            env.putAll(Map.of("WORKER_CONCURRENCY", "4", "WORKER_HEARTBEAT", "1s", "WORKER_LEASE", "4s", "WORKER_SLOT_WAIT", "1s",
                    "WORKER_TIMEOUT_GRACE", "3s", "WORKER_TIMEOUT", "5s", "QUEUED_TIMEOUT", "10s", "RECONCILE_AFTER", "3s", "RECOVERY_INTERVAL", "500ms"));
            env.putAll(environment);
            Path output = Path.of("target", "logs", name + ".log");
            Files.createDirectories(output.getParent());
            ProcessBuilder builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-Xmx256m",
                    "-XX:TieredStopAtLevel=1", "-jar", jar.toString()).redirectErrorStream(true).redirectOutput(output.toFile());
            builder.environment().putAll(env);
            Process process = builder.start();
            Reaper.PROCESSES.add(process);
            log.info("Started {} with pid {}", name, process.pid());
            return new Service(name, process, port);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static void awaitReady(Service service) {
        try (HttpClient client = HttpClient.newHttpClient()) {
            HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + service.port() + "/actuator/health/readiness")).build();
            // Same thread: another one would wait for this class to finish initializing.
            Awaitility.await(service.name() + " is ready").pollInSameThread().atMost(Duration.ofSeconds(120)).pollInterval(Duration.ofMillis(300)).ignoreExceptions()
                    .until(() -> {
                        if (!service.process().isAlive()) {
                            throw new AssertionError(service.name() + " died, see target/logs");
                        }
                        return client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode() == 200;
                    });
        }
    }

    /** Waits until the worker consumes partitions of all job topics, that is, until the dispatcher can choose it. */
    static void awaitReachable(String workerName) {
        Awaitility.await(workerName + " has partitions").pollInSameThread().atMost(Duration.ofSeconds(60)).until(() -> JDBC.sql("""
                SELECT count(*) FROM workers WHERE name = ? AND status = 'ONLINE' AND (SELECT count(*) FROM jsonb_object_keys(partitions)) = 4""")
                .param(workerName).query(Integer.class).single() == 1);
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }
}
