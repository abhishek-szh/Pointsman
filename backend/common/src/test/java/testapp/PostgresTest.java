package testapp;

import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;

/** Base for tests against a real PostgreSQL. One container per JVM; every test creates its own organization. */
@SpringBootTest(classes = TestApp.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
public abstract class PostgresTest {

    @SuppressWarnings("resource") // stopped by Ryuk when the JVM exits
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired
    protected JdbcClient jdbc;

    @DynamicPropertySource
    static void postgres(DynamicPropertyRegistry registry) {
        POSTGRES.start();
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.kafka.admin.auto-create", () -> false);
        registry.add("spring.kafka.listener.auto-startup", () -> false);
        registry.add("logging.structured.format.console", () -> "");
    }

    protected UUID organization() {
        UUID org = UUID.randomUUID();
        jdbc.sql("INSERT INTO organizations (id, name, slug) VALUES (?, 'Test', ?)").params(org, org.toString()).update();
        jdbc.sql("INSERT INTO queues (id, organization_id, name) VALUES (?, ?, 'default')").params(UUID.randomUUID(), org).update();
        policy(org, "default", 3, true);
        return org;
    }

    protected UUID policy(UUID org, String name, int attempts, boolean deadLetter) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO retry_policies (id, organization_id, name, max_attempts, initial_delay_ms, multiplier, max_delay_ms, dead_letter)
                VALUES (?, ?, ?, ?, 0, 1, 0, ?)""").params(id, org, name, attempts, deadLetter).update();
        return id;
    }

    protected UUID worker(int slots, String... taskTypes) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO workers (id, name, status, task_types, max_concurrency, partitions)
                VALUES (?, 'test-worker', 'ONLINE', ?, ?, CAST(? AS jsonb))""")
                .params(id, taskTypes, slots, """
                        {"pointsman.jobs.high": [0], "pointsman.jobs.normal": [1], "pointsman.jobs.low": [2], "pointsman.jobs.retry": [3]}""")
                .update();
        return id;
    }

    protected String status(UUID jobId) {
        return jdbc.sql("SELECT status FROM jobs WHERE id = ?").param(jobId).query(String.class).single();
    }

    /** Puts a job in the state the dispatcher leaves it in. */
    protected UUID queue(UUID jobId) {
        UUID dispatchId = UUID.randomUUID();
        jdbc.sql("UPDATE jobs SET status = 'QUEUED', queued_at = now(), dispatch_id = ? WHERE id = ? AND status IN ('PENDING', 'RETRYING')")
                .params(dispatchId, jobId).update();
        return dispatchId;
    }
}
